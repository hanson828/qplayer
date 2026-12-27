package dev.t1m3.qplayer.plugin;

import dev.t1m3.qplayer.store.StorageFiles;

import org.mozilla.javascript.BaseFunction;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.NativeArray;
import org.mozilla.javascript.NativeObject;
import org.mozilla.javascript.RhinoException;
import org.mozilla.javascript.Script;
import org.mozilla.javascript.ScriptRuntime;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.Undefined;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * One isolated Rhino actor for one enabled source plugin.
 *
 * <p>Only safe standard objects and the narrow {@code qplayer.call()} bridge are
 * installed. Java/Packages/require-from-outside-the-package are unavailable.
 * Every JS entry point runs on the actor thread in interpreted mode and is
 * guarded by Rhino's instruction observer.
 */
public final class PluginRuntime implements AutoCloseable {
    private static final long MAX_MODULE_BYTES = 4L * 1024L * 1024L;
    private static final int MAX_RESULT_DEPTH = 32;
    private static final int MAX_RESULT_NODES = 500_000;
    private static final long MAX_RESULT_STRING_CHARS = 24L * 1024L * 1024L;
    /** Large playlists need several song-detail batches after playlist/detail.
      * Rhino computation is still interrupted by the same deadline. */
    private static final long DEFAULT_CALL_TIMEOUT_MS = 90_000L;
    private static final ScheduledExecutorService TIMEOUTS = createTimeoutScheduler();

    private static ScheduledExecutorService createTimeoutScheduler() {
        java.util.concurrent.ScheduledThreadPoolExecutor exec =
                new java.util.concurrent.ScheduledThreadPoolExecutor(
                        1, daemonFactory("qplayer-plugin-timeouts"));
        exec.setRemoveOnCancelPolicy(true);
        return exec;
    }

    private final Path root;
    private final PluginManifest manifest;
    private final PluginHostApi hostApi;
    private final Set<PluginPermission> permissions;
    private final ExecutorService actor;
    private final SandboxContextFactory contexts = new SandboxContextFactory();
    private final Map<String, Scriptable> modules = new LinkedHashMap<>();
    private final Set<CompletableFuture<?>> pendingCalls = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;
    private volatile boolean hasBackgroundTick;
    private volatile Scriptable scope;
    private volatile Scriptable handlers;
    private volatile Scriptable registered;

    private PluginRuntime(Path root, PluginManifest manifest, PluginHostApi hostApi) {
        this.root = root.toAbsolutePath().normalize();
        this.manifest = manifest;
        this.hostApi = hostApi;
        this.permissions = manifest.permissionSet();
        this.actor = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(),
                daemonFactory("qplayer-plugin-" + manifest.id)) {
            @Override protected void terminated() {
                modules.clear();
                scope = null;
                handlers = null;
                registered = null;
            }
        };
    }

    public static PluginRuntime start(Path root, PluginManifest manifest, PluginHostApi hostApi)
            throws IOException {
        if (root == null || manifest == null || hostApi == null) {
            throw new IllegalArgumentException("root, manifest and hostApi are required");
        }
        manifest.validate();
        PluginRuntime runtime = new PluginRuntime(root, manifest, hostApi);
        try {
            runtime.submit(runtime::initialize).get(DEFAULT_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            return runtime;
        } catch (Exception e) {
            runtime.close();
            Throwable cause = unwrap(e);
            if (cause instanceof IOException) throw (IOException) cause;
            throw new PluginExecutionException("failed to start plugin " + manifest.id, cause);
        }
    }

    public PluginManifest manifest() { return manifest; }

    boolean hasBackgroundTick() { return hasBackgroundTick; }

    public CompletableFuture<Boolean> hasHandler(String name) {
        return submit(() -> handler(name) != null);
    }

    public CompletableFuture<Object> invoke(String name, Map<String, Object> arguments) {
        return invoke(name, arguments, false);
    }

    /** {@code discardResult} still waits for a returned promise (so background
     *  work runs) but skips converting the JS value into Java maps — background
     *  ticks that build a dialog tree must not clone it onto the Java heap. */
    public CompletableFuture<Object> invoke(String name, Map<String, Object> arguments,
                                            boolean discardResult) {
        if (name == null || name.isEmpty()) {
            return failed(new IllegalArgumentException("handler name is empty"));
        }
        CompletableFuture<Object> result = new CompletableFuture<>();
        pendingCalls.add(result);
        if (closed) {
            pendingCalls.remove(result);
            result.completeExceptionally(new IllegalStateException("plugin runtime is closed"));
            return result;
        }
        submit(() -> {
            if (closed || result.isDone()) return null;
            Function function = handler(name);
            if (function == null) throw new PluginExecutionException(
                    "plugin " + manifest.id + " does not implement " + name);
            Context cx = contexts.enterContext();
            contexts.beginDeadline(DEFAULT_CALL_TIMEOUT_MS);
            try {
                Object argument = toJs(cx, arguments != null ? arguments : Collections.emptyMap(), scope);
                Object returned = function.call(cx, scope, handlers, new Object[]{argument});
                settle(cx, returned, result, discardResult);
                cx.processMicrotasks();
            } finally {
                contexts.clearDeadline();
                Context.exit();
            }
            return null;
        }).whenComplete((ignored, error) -> {
            if (error != null) result.completeExceptionally(unwrap(error));
        });
        java.util.concurrent.ScheduledFuture<?> timeout = TIMEOUTS.schedule(
                () -> result.completeExceptionally(new TimeoutException(
                        "plugin call timed out: " + manifest.id + "." + name)),
                DEFAULT_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        result.whenComplete((value, error) -> {
            pendingCalls.remove(result);
            timeout.cancel(false);
        });
        return result;
    }

    private Void initialize() throws IOException {
        Context cx = contexts.enterContext();
        contexts.beginDeadline(DEFAULT_CALL_TIMEOUT_MS);
        try {
            scope = cx.initSafeStandardObjects(null, false);
            NativeObject qplayer = new NativeObject();
            qplayer.setParentScope(scope);
            qplayer.setPrototype(ScriptableObject.getObjectPrototype(scope));
            qplayer.put("call", qplayer, hostCall());
            qplayer.put("register", qplayer, register());
            qplayer.put("pluginId", qplayer, manifest.id);
            ScriptableObject.putProperty(scope, "qplayer", qplayer);
            Scriptable exports = loadModule(cx, normalizeModule(manifest.entry, null));
            Scriptable plugin = registered != null ? registered : exports;
            Object rawHandlers = ScriptableObject.getProperty(plugin, "handlers");
            if (!(rawHandlers instanceof Scriptable)) {
                throw new PluginExecutionException("plugin entry must export { handlers: {...} }");
            }
            handlers = (Scriptable) rawHandlers;
            for (ProviderCapability capability : manifest.capabilitySet()) {
                if (handler(capability.wireName()) == null) {
                    throw new PluginExecutionException("plugin advertises but does not implement "
                            + capability.wireName());
                }
            }
            for (PluginManifest.UiContribution contribution : manifest.ui) {
                String name = "ui." + contribution.id;
                if (handler(name) == null) {
                    throw new PluginExecutionException("plugin UI does not implement " + name);
                }
            }
            hasBackgroundTick = handler("backgroundTick") != null;
            cx.processMicrotasks();
            return null;
        } finally {
            contexts.clearDeadline();
            Context.exit();
        }
    }

    private Function handler(String name) {
        if (handlers == null) return null;
        Object value = ScriptableObject.getProperty(handlers, name);
        return value instanceof Function ? (Function) value : null;
    }

    private Scriptable loadModule(Context cx, String relativePath) throws IOException {
        Scriptable cached = modules.get(relativePath);
        if (cached != null) return cached;
        Path path = resolveModule(relativePath);
        long size = Files.size(path);
        if (size < 0 || size > MAX_MODULE_BYTES) throw new IOException("plugin module is too large");
        String source = StorageFiles.readUtf8(path);
        String wrapped = "(function(exports,module,require,qplayer){\n" + source
                + "\n;return module.exports;\n})";
        Script script = cx.compileString(wrapped, manifest.id + "/" + relativePath, 1, null);
        Object evaluated = script.exec(cx, scope);
        if (!(evaluated instanceof Function)) throw new IOException("invalid plugin module " + relativePath);
        NativeObject exports = new NativeObject();
        NativeObject module = new NativeObject();
        exports.setParentScope(scope);
        module.setParentScope(scope);
        module.put("exports", module, exports);
        String parent = parentPath(relativePath);
        BaseFunction require = require(parent);
        Object returned = ((Function) evaluated).call(cx, scope, scope,
                new Object[]{exports, module, require, ScriptableObject.getProperty(scope, "qplayer")});
        Object finalExports = ScriptableObject.getProperty(module, "exports");
        Scriptable result = finalExports instanceof Scriptable
                ? (Scriptable) finalExports
                : toJsObject(cx, Collections.singletonMap("default", fromJs(returned)), scope);
        modules.put(relativePath, result);
        return result;
    }

    private BaseFunction require(String parent) {
        return new BaseFunction() {
            @Override public Object call(Context cx, Scriptable callScope, Scriptable thisObj, Object[] args) {
                if (args.length != 1 || !(args[0] instanceof String)) {
                    throw Context.reportRuntimeError("require expects one relative path");
                }
                try {
                    return loadModule(cx, normalizeModule((String) args[0], parent));
                } catch (IOException e) {
                    throw Context.reportRuntimeError("cannot load plugin module: " + e.getMessage());
                }
            }
        };
    }

    private BaseFunction register() {
        return new BaseFunction() {
            @Override public Object call(Context cx, Scriptable callScope, Scriptable thisObj, Object[] args) {
                if (args.length != 1 || !(args[0] instanceof Scriptable)) {
                    throw Context.reportRuntimeError("qplayer.register expects one plugin object");
                }
                if (registered != null) throw Context.reportRuntimeError("plugin registered twice");
                registered = (Scriptable) args[0];
                return Undefined.instance;
            }
        };
    }

    private BaseFunction hostCall() {
        return new BaseFunction() {
            @Override public Object call(Context cx, Scriptable callScope, Scriptable thisObj, Object[] args) {
                String method = args.length > 0 ? Context.toString(args[0]) : "";
                PluginPermission required = PluginHostMethods.requiredPermission(method);
                if ((required == null && !isUnprivilegedMethod(method))
                        || (required != null && !permissions.contains(required))) {
                    throw Context.reportRuntimeError("permission denied for host method " + method);
                }
                Map<String, Object> arguments = args.length > 1
                        ? asMap(fromJs(args[1])) : Collections.emptyMap();
                CompletableFuture<Object> future = hostApi.call(manifest.id, method, arguments);
                final Function[] resolution = new Function[2];
                BaseFunction executor = new BaseFunction() {
                    @Override public Object call(Context ignored, Scriptable s, Scriptable t, Object[] functions) {
                        resolution[0] = (Function) functions[0];
                        resolution[1] = (Function) functions[1];
                        return Undefined.instance;
                    }
                };
                Object promise = cx.newObject(scope, "Promise", new Object[]{executor});
                if (future.isDone()) {
                    // Synchronous host calls (storage/credentials/crypto) settle immediately on
                    // the active Context, avoiding an extra actor queue hop and Context creation.
                    Object value = null;
                    Throwable failure = null;
                    try {
                        value = future.join();
                    } catch (Throwable error) {
                        failure = error;
                    }
                    if (failure == null) {
                        Object jsValue;
                        try {
                            jsValue = toJs(cx, value, scope);
                        } catch (Throwable conversionError) {
                            resolution[1].call(cx, scope, scope,
                                    new Object[]{String.valueOf(unwrap(conversionError).getMessage())});
                            return promise;
                        }
                        resolution[0].call(cx, scope, scope, new Object[]{jsValue});
                    } else {
                        resolution[1].call(cx, scope, scope,
                                new Object[]{String.valueOf(unwrap(failure).getMessage())});
                    }
                    return promise;
                }
                future.whenComplete((value, error) -> submit(() -> {
                    if (closed || scope == null) return null;
                    Context callback = contexts.enterContext();
                    contexts.beginDeadline(DEFAULT_CALL_TIMEOUT_MS);
                    try {
                        if (error == null) {
                            Object jsValue;
                            boolean converted = true;
                            try {
                                jsValue = toJs(callback, value, scope);
                            } catch (Throwable conversionError) {
                                converted = false;
                                jsValue = String.valueOf(unwrap(conversionError).getMessage());
                            }
                            if (converted) {
                                resolution[0].call(callback, scope, scope, new Object[]{jsValue});
                            } else {
                                resolution[1].call(callback, scope, scope, new Object[]{jsValue});
                            }
                        } else {
                            resolution[1].call(callback, scope, scope,
                                    new Object[]{String.valueOf(unwrap(error).getMessage())});
                        }
                        callback.processMicrotasks();
                    } finally {
                        contexts.clearDeadline();
                        Context.exit();
                    }
                    return null;
                }));
                return promise;
            }
        };
    }

    private void settle(Context cx, Object value, CompletableFuture<Object> target,
                        boolean discardResult) {
        if (!(value instanceof Scriptable)) {
            target.complete(discardResult ? null : fromJs(value));
            return;
        }
        Object then = ScriptableObject.getProperty((Scriptable) value, "then");
        if (!(then instanceof Function)) {
            target.complete(discardResult ? null : fromJs(value));
            return;
        }
        BaseFunction resolve = new BaseFunction() {
            @Override public Object call(Context ignored, Scriptable s, Scriptable t, Object[] args) {
                try {
                    target.complete(discardResult ? null
                            : fromJs(args.length > 0 ? args[0] : null));
                } catch (Throwable error) {
                    target.completeExceptionally(error);
                }
                return Undefined.instance;
            }
        };
        BaseFunction reject = new BaseFunction() {
            @Override public Object call(Context ignored, Scriptable s, Scriptable t, Object[] args) {
                try {
                    target.completeExceptionally(new PluginExecutionException(
                            rejectionMessage(args.length > 0 ? args[0] : null)));
                } catch (Throwable error) {
                    target.completeExceptionally(error);
                }
                return Undefined.instance;
            }
        };
        ((Function) then).call(cx, scope, (Scriptable) value, new Object[]{resolve, reject});
    }

    /** A rejected plugin promise usually carries a JS {@code Error} whose message is
     *  the user-facing reason the source reported ("操作过于频繁…"). Stringifying the
     *  Error itself would prefix it with "Error: " and that whole string then ends up
     *  in a toast, so read the message property when there is one. */
    private static String rejectionMessage(Object rejected) {
        if (rejected instanceof Scriptable) {
            Object message = ScriptableObject.getProperty((Scriptable) rejected, "message");
            if (message != null && message != Scriptable.NOT_FOUND && message != Undefined.instance) {
                String text = Context.toString(message).trim();
                if (!text.isEmpty()) return text;
            }
        }
        if (rejected == null) return "plugin promise rejected";
        String text = Context.toString(rejected).trim();
        return text.isEmpty() ? "plugin promise rejected" : text;
    }


    private static boolean isUnprivilegedMethod(String method) {
        return method.startsWith("storage.") || method.startsWith("crypto.")
                || method.startsWith("compression.") || method.startsWith("events.")
                || method.startsWith("qr.");
    }

    private String normalizeModule(String requested, String parent) {
        if (requested == null || requested.isEmpty() || requested.contains(":")) {
            throw new PluginExecutionException("invalid module path");
        }
        if (parent != null && !(requested.startsWith("./") || requested.startsWith("../"))) {
            throw new PluginExecutionException("only relative plugin modules may be required");
        }
        String combined = parent == null || parent.isEmpty() ? requested : parent + "/" + requested;
        Path normalized = Paths.get(combined).normalize();
        if (normalized.isAbsolute() || normalized.startsWith("..")) {
            throw new PluginExecutionException("module escapes plugin package");
        }
        String value = normalized.toString().replace('\\', '/');
        if (!value.endsWith(".js")) value += ".js";
        PluginManifest.requirePackagePath("module", value, ".js");
        return value;
    }

    private Path resolveModule(String relative) throws IOException {
        Path path = root.resolve(relative).normalize();
        if (!path.startsWith(root) || !Files.isRegularFile(path)) {
            throw new IOException("plugin module not found: " + relative);
        }
        return path;
    }

    private static String parentPath(String relative) {
        int slash = relative.lastIndexOf('/');
        return slash < 0 ? "" : relative.substring(0, slash);
    }

    private <T> CompletableFuture<T> submit(CheckedSupplier<T> supplier) {
        if (closed) {
            return failed(new IllegalStateException("plugin runtime is closed"));
        }
        ActorTask<T> task = new ActorTask<>(supplier);
        try {
            actor.execute(task);
        } catch (java.util.concurrent.RejectedExecutionException error) {
            task.future.completeExceptionally(new IllegalStateException(
                    "plugin runtime is closed", error));
        }
        return task.future;
    }

    @Override public void close() {
        closed = true;
        List<Runnable> dropped = actor.shutdownNow();
        IllegalStateException closedError = new IllegalStateException("plugin runtime is closed");
        for (Runnable task : dropped) {
            if (task instanceof ActorTask) {
                ((ActorTask<?>) task).failClosed(closedError);
            }
        }
        for (CompletableFuture<?> pending : pendingCalls) {
            pending.completeExceptionally(closedError);
        }
        pendingCalls.clear();
    }

    private final class ActorTask<T> implements Runnable {
        final CheckedSupplier<T> supplier;
        final CompletableFuture<T> future = new CompletableFuture<>();

        ActorTask(CheckedSupplier<T> supplier) {
            this.supplier = supplier;
        }

        @Override public void run() {
            if (closed) {
                future.completeExceptionally(new IllegalStateException("plugin runtime is closed"));
                return;
            }
            try {
                future.complete(supplier.get());
            } catch (Throwable error) {
                future.completeExceptionally(error);
            }
        }

        void failClosed(IllegalStateException error) {
            future.completeExceptionally(error);
        }
    }

    private static Scriptable toJsObject(Context cx, Map<String, Object> value, Scriptable scope) {
        Scriptable object = cx.newObject(scope);
        for (Map.Entry<String, Object> entry : value.entrySet()) {
            putJsProperty(object, entry.getKey(), toJs(cx, entry.getValue(), scope));
        }
        return object;
    }

    private static Object toJs(Context cx, Object value, Scriptable parent) {
        if (value == null) return null;
        if (value instanceof String || value instanceof Number || value instanceof Boolean
                || value instanceof Scriptable) return value;
        if (value instanceof Map) {
            Scriptable object = cx.newObject(parent);
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                String key = String.valueOf(entry.getKey());
                putJsProperty(object, key, toJs(cx, entry.getValue(), parent));
            }
            return object;
        }
        if (value instanceof java.util.Collection) {
            java.util.Collection<?> collection = (java.util.Collection<?>) value;
            Object[] items = new Object[collection.size()];
            int i = 0;
            for (Object item : collection) items[i++] = toJs(cx, item, parent);
            return cx.newArray(parent, items);
        }
        if (value instanceof Iterable) {
            List<Object> values = new ArrayList<>();
            for (Object item : (Iterable<?>) value) values.add(toJs(cx, item, parent));
            return cx.newArray(parent, values.toArray());
        }
        return String.valueOf(value);
    }

    private static Object fromJs(Object value) {
        if (value == null || value == Undefined.instance || value == Scriptable.NOT_FOUND) {
            return null;
        }
        if (value instanceof String) {
            if (((String) value).length() > MAX_RESULT_STRING_CHARS) {
                throw new PluginExecutionException("plugin value contains too much text");
            }
            return value;
        }
        if (value instanceof Boolean || value instanceof Integer || value instanceof Long) {
            return value;
        }
        if (value instanceof Double) {
            if (!Double.isFinite((Double) value)) {
                throw new PluginExecutionException("plugin value contains a non-finite number");
            }
            return value;
        }
        if (value instanceof Float) {
            if (!Float.isFinite((Float) value)) {
                throw new PluginExecutionException("plugin value contains a non-finite number");
            }
            return value;
        }
        return fromJs(value, new ConversionBudget(), 0);
    }

    private static Object fromJs(Object value, ConversionBudget budget, int depth) {
        if (depth > MAX_RESULT_DEPTH) {
            throw new PluginExecutionException("plugin value nesting is too deep");
        }
        if (++budget.nodes > MAX_RESULT_NODES) {
            throw new PluginExecutionException("plugin value contains too many items");
        }
        if (value == null || value == Undefined.instance || value == Scriptable.NOT_FOUND) return null;
        // Rhino represents concatenated/template strings as ConsString. Never leak
        // engine-specific CharSequence implementations into the host ABI.
        if (value instanceof CharSequence) {
            String text = value.toString();
            budget.stringChars += text.length();
            if (budget.stringChars > MAX_RESULT_STRING_CHARS) {
                throw new PluginExecutionException("plugin value contains too much text");
            }
            return text;
        }
        if (value instanceof Double && !Double.isFinite((Double) value)) {
            throw new PluginExecutionException("plugin value contains a non-finite number");
        }
        if (value instanceof Float && !Float.isFinite((Float) value)) {
            throw new PluginExecutionException("plugin value contains a non-finite number");
        }
        if (value instanceof NativeArray) {
            NativeArray array = (NativeArray) value;
            long length = array.getLength();
            if (length > MAX_RESULT_NODES) {
                throw new PluginExecutionException("plugin array is too large");
            }
            enterObject(array, budget);
            try {
                List<Object> out = new ArrayList<>((int) length);
                for (int i = 0; i < length; i++) {
                    out.add(fromJs(array.get(i, array), budget, depth + 1));
                }
                return out;
            } finally {
                leaveObject(budget);
            }
        }
        if (value instanceof Scriptable) {
            Scriptable object = (Scriptable) value;
            enterObject(object, budget);
            try {
                Object[] ids = object.getIds();
                if (ids.length > MAX_RESULT_NODES) {
                    throw new PluginExecutionException("plugin object has too many properties");
                }
                int capacity = Math.max(4, (int) ((ids.length * 4L) / 3L) + 1);
                Map<String, Object> out = new LinkedHashMap<>(capacity);
                for (Object id : ids) {
                    String key = String.valueOf(id);
                    Object member = id instanceof Number
                            ? object.get(((Number) id).intValue(), object)
                            : object.get(key, object);
                    // Optional JS object fields follow JSON object semantics.
                    // Preserve explicit null, but do not turn undefined into a
                    // supplied argument (for example a GET request's body).
                    if (member != Undefined.instance
                            && member != Scriptable.NOT_FOUND
                            && !(member instanceof Function)) {
                        out.put(key, fromJs(member, budget, depth + 1));
                    }
                }
                return out;
            } finally {
                leaveObject(budget);
            }
        }
        return value;
    }

    private static void enterObject(Scriptable object, ConversionBudget budget) {
        for (int i = 0; i < budget.activeDepth; i++) {
            if (budget.active[i] == object) {
                throw new PluginExecutionException("plugin value contains a cycle");
            }
        }
        if (budget.activeDepth >= budget.active.length) {
            throw new PluginExecutionException("plugin value nesting is too deep");
        }
        budget.active[budget.activeDepth++] = object;
    }

    private static void leaveObject(ConversionBudget budget) {
        budget.active[--budget.activeDepth] = null;
    }

    private static final class ConversionBudget {
        int nodes;
        long stringChars;
        int activeDepth;
        final Scriptable[] active = new Scriptable[MAX_RESULT_DEPTH + 1];
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : Collections.emptyMap();
    }

    private static void putJsProperty(Scriptable object, String key, Object val) {
        int index = parseJsArrayIndex(key);
        if (index >= 0) {
            object.put(index, object, val);
        } else {
            object.put(key, object, val);
        }
    }

    private static int parseJsArrayIndex(String key) {
        if (key == null || key.isEmpty()) return -1;
        int len = key.length();
        if (len == 1) {
            char c = key.charAt(0);
            return (c >= '0' && c <= '9') ? (c - '0') : -1;
        }
        if (len > 10 || key.charAt(0) < '1' || key.charAt(0) > '9') return -1;
        long value = 0L;
        for (int i = 0; i < len; i++) {
            char c = key.charAt(i);
            if (c < '0' || c > '9') return -1;
            value = value * 10L + (c - '0');
        }
        return value <= Integer.MAX_VALUE ? (int) value : -1;
    }

    private static Throwable unwrap(Throwable error) {
        Throwable value = error;
        while ((value instanceof CompletionException || value instanceof java.util.concurrent.ExecutionException)
                && value.getCause() != null) value = value.getCause();
        if (value instanceof RhinoException) {
            return new PluginExecutionException(((RhinoException) value).details(), value);
        }
        return value;
    }

    private static <T> CompletableFuture<T> failed(Throwable error) {
        CompletableFuture<T> future = new CompletableFuture<>();
        future.completeExceptionally(error);
        return future;
    }

    private static ThreadFactory daemonFactory(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    private interface CheckedSupplier<T> { T get() throws Exception; }

    private final class SandboxContextFactory extends ContextFactory {
        private final ThreadLocal<Long> deadline = new ThreadLocal<>();

        @Override protected Context makeContext() {
            Context context = super.makeContext();
            context.setOptimizationLevel(-1);
            context.setLanguageVersion(Context.VERSION_ES6);
            context.setInstructionObserverThreshold(10_000);
            context.setClassShutter(className -> false);
            return context;
        }

        void beginDeadline(long timeoutMs) {
            deadline.set(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs));
        }

        void clearDeadline() { deadline.remove(); }

        @Override protected void observeInstructionCount(Context context, int instructionCount) {
            if (closed || Thread.currentThread().isInterrupted()) {
                throw new PluginExecutionException("plugin runtime is closed");
            }
            Long limit = deadline.get();
            if (limit != null && System.nanoTime() > limit) {
                throw new PluginExecutionException("plugin JavaScript timed out");
            }
        }
    }
}
