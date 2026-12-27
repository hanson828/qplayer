package dev.t1m3.qplayer.plugin;

import static dev.t1m3.qplayer.plugin.PluginHashes.hex;

import com.google.gson.Gson;
import dev.t1m3.qplayer.store.StorageFiles;
import dev.t1m3.qplayer.util.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** Owns enabled runtimes independently of any QML/render-thread lifecycle. */
public final class PluginManager implements AutoCloseable {
    private static final Pattern HEX64 = Pattern.compile("[a-fA-F0-9]{64}");
    private final Path pluginsRoot;
    private final PluginRegistry registry;
    private final PluginHostApi hostApi;
    private final ConcurrentHashMap<String, PluginRuntime> runtimes = new ConcurrentHashMap<>();
    private final Set<String> backgroundHandlers = ConcurrentHashMap.newKeySet();
    private final Set<PluginRuntime> backgroundBusy = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService background =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "qplayer-plugin-background");
                thread.setDaemon(true);
                return thread;
            });
    private ScheduledFuture<?> backgroundTicker;
    private final Gson gson = new Gson();

    public PluginManager(Path pluginsRoot, PluginRegistry registry, PluginHostApi hostApi) {
        this.pluginsRoot = pluginsRoot.toAbsolutePath().normalize();
        this.registry = registry;
        this.hostApi = hostApi;
    }

    private void syncBackgroundTicker() {
        if (backgroundHandlers.isEmpty()) {
            if (backgroundTicker != null) {
                backgroundTicker.cancel(false);
                backgroundTicker = null;
            }
        } else if (backgroundTicker == null || backgroundTicker.isCancelled()) {
            backgroundTicker = background.scheduleAtFixedRate(this::tickBackgroundPlugins,
                    1L, 1L, TimeUnit.SECONDS);
        }
    }

    public synchronized void startEnabled() {
        List<PluginRegistry.Entry> toStart = new ArrayList<>();
        for (PluginRegistry.Entry entry : registry.entries()) {
            if (entry.enabled && !runtimes.containsKey(entry.id)) toStart.add(entry);
        }
        if (toStart.isEmpty()) return;
        if (toStart.size() == 1) {
            startOrDisable(toStart.get(0));
            return;
        }
        int poolSize = Math.min(4, toStart.size());
        ExecutorService bootPool = Executors.newFixedThreadPool(poolSize, r -> {
            Thread t = new Thread(r, "qplayer-plugin-boot");
            t.setDaemon(true);
            return t;
        });
        final Object abortLock = new Object();
        final boolean[] abortedFlag = new boolean[1];
        final Map<String, PreparedStart> preparedById = new LinkedHashMap<>();
        List<Future<PreparedStart>> futures = new ArrayList<>(toStart.size());
        boolean[] handled = new boolean[toStart.size()];
        try {
            for (PluginRegistry.Entry entry : toStart) {
                futures.add(bootPool.submit(() -> {
                    PreparedStart prepared = prepareStart(entry);
                    boolean shouldDiscard;
                    synchronized (abortLock) {
                        shouldDiscard = abortedFlag[0];
                        if (!shouldDiscard) {
                            preparedById.put(entry.id, prepared);
                        }
                    }
                    if (shouldDiscard) {
                        discardPreparedStart(entry.id, prepared);
                    }
                    return prepared;
                }));
            }
            for (int i = 0; i < toStart.size(); i++) {
                PluginRegistry.Entry entry = toStart.get(i);
                try {
                    PreparedStart prepared = futures.get(i).get();
                    synchronized (abortLock) {
                        preparedById.remove(entry.id);
                    }
                    handled[i] = true;
                    if (prepared.error != null) {
                        handleStartFailure(entry, prepared.error);
                    } else {
                        commitPreparedStart(entry, prepared);
                    }
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (ExecutionException error) {
                    synchronized (abortLock) {
                        preparedById.remove(entry.id);
                    }
                    handled[i] = true;
                    handleStartFailure(entry, error.getCause() != null ? error.getCause() : error);
                } catch (Exception error) {
                    synchronized (abortLock) {
                        preparedById.remove(entry.id);
                    }
                    handled[i] = true;
                    handleStartFailure(entry, error);
                }
            }
        } finally {
            List<Map.Entry<String, PreparedStart>> uncommitted;
            synchronized (abortLock) {
                abortedFlag[0] = true;
                uncommitted = new ArrayList<>(preparedById.entrySet());
                preparedById.clear();
            }
            for (Map.Entry<String, PreparedStart> leftover : uncommitted) {
                discardPreparedStart(leftover.getKey(), leftover.getValue());
            }
            bootPool.shutdownNow();
            for (int i = 0; i < futures.size(); i++) {
                if (handled[i]) continue;
                Future<PreparedStart> future = futures.get(i);
                future.cancel(true);
                if (future.isDone() && !future.isCancelled()) {
                    try {
                        discardPreparedStart(toStart.get(i).id, future.get());
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private void startOrDisable(PluginRegistry.Entry entry) {
        try { start(entry); }
        catch (Exception error) { handleStartFailure(entry, error); }
    }

    private void handleStartFailure(PluginRegistry.Entry entry, Throwable error) {
        Logger.warn("plugin {} failed integrity/startup checks and was disabled: {}",
                entry.id, error.getMessage());
        try { registry.setEnabled(entry.id, false); }
        catch (IOException saveError) {
            Logger.warn("plugin {} disabled state could not be saved: {}",
                    entry.id, saveError.getMessage());
        }
    }

    private static final class PreparedStart {
        final PluginManifest manifest;
        final PluginRuntime runtime;
        final Throwable error;
        final AtomicBoolean discarded = new AtomicBoolean(false);

        PreparedStart(PluginManifest manifest, PluginRuntime runtime, Throwable error) {
            this.manifest = manifest;
            this.runtime = runtime;
            this.error = error;
        }
    }

    private void discardPreparedStart(String pluginId, PreparedStart prepared) {
        if (prepared == null || prepared.runtime == null || !prepared.discarded.compareAndSet(false, true)) {
            return;
        }
        try {
            prepared.runtime.close();
        } catch (Throwable ignored) {
        }
        if (hostApi instanceof PolicyAwarePluginHostApi) {
            ((PolicyAwarePluginHostApi) hostApi).unregister(pluginId);
        }
    }

    private PreparedStart prepareStart(PluginRegistry.Entry entry) {
        PluginRuntime runtime = null;
        boolean registered = false;
        try {
            Path root = pluginsRoot.resolve(entry.id).resolve(entry.activeVersion).normalize();
            if (!root.startsWith(pluginsRoot) || !Files.isDirectory(root)) {
                throw new IOException("active plugin files are missing");
            }
            byte[] verifiedManifest = verifyInstalledFiles(root, entry);
            String manifestJson = verifiedManifest != null
                    ? new String(verifiedManifest, java.nio.charset.StandardCharsets.UTF_8)
                    : StorageFiles.readUtf8(root.resolve("plugin.json"));
            PluginManifest manifest = gson.fromJson(manifestJson, PluginManifest.class);
            if (manifest == null || !entry.id.equals(manifest.id)
                    || !entry.activeVersion.equals(manifest.version)) {
                throw new IOException("installed plugin manifest does not match registry");
            }
            manifest.validate();
            PluginCompatibility.requireCompatible(manifest);
            if (!entry.permissionSet().containsAll(manifest.permissionSet())) {
                throw new SecurityException("plugin requests permissions that were not granted");
            }
            if (hostApi instanceof PolicyAwarePluginHostApi) {
                ((PolicyAwarePluginHostApi) hostApi).register(manifest);
                registered = true;
            }
            runtime = PluginRuntime.start(root, manifest, hostApi);
            return new PreparedStart(manifest, runtime, null);
        } catch (Throwable error) {
            if (runtime != null) runtime.close();
            if (registered && hostApi instanceof PolicyAwarePluginHostApi) {
                ((PolicyAwarePluginHostApi) hostApi).unregister(entry.id);
            }
            return new PreparedStart(null, null, error);
        }
    }

    private void commitPreparedStart(PluginRegistry.Entry entry, PreparedStart prepared) {
        runtimes.put(entry.id, prepared.runtime);
        if (prepared.manifest.permissionSet().contains(PluginPermission.BACKGROUND_TIMERS)
                && prepared.runtime.hasBackgroundTick()) {
            backgroundHandlers.add(entry.id);
            syncBackgroundTicker();
        }
    }

    public synchronized boolean enable(String pluginId) throws IOException {
        PluginRegistry.Entry entry = registry.get(pluginId);
        if (entry == null) throw new IllegalArgumentException("unknown plugin " + pluginId);
        PluginRuntime current = runtimes.get(pluginId);
        if (current != null && !entry.activeVersion.equals(current.manifest().version)) {
            runtimes.remove(pluginId);
            backgroundHandlers.remove(pluginId);
            backgroundBusy.remove(current);
            syncBackgroundTicker();
            current.close();
            if (hostApi instanceof PolicyAwarePluginHostApi) {
                ((PolicyAwarePluginHostApi) hostApi).unregister(pluginId);
            }
            current = null;
        }
        if (current == null) start(entry);
        if (!entry.enabled) registry.setEnabled(pluginId, true);
        return true;
    }

    public boolean isEnabled(String pluginId) {
        return pluginId != null && runtimes.containsKey(pluginId);
    }

    /** Install/update and switch runtimes as one recoverable operation. A staged
     * package is already preflighted by the installer; if real-host startup still
     * fails, restore the previous registry entry and runtime before returning. */
    public synchronized void installAndEnable(PluginInstaller installer,
                                               VerifiedPluginPackage pkg,
                                               Set<PluginPermission> grants)
            throws IOException {
        if (installer == null || pkg == null || grants == null) {
            throw new IllegalArgumentException("installer, package and grants are required");
        }
        String pluginId = pkg.manifest().id;
        PluginRegistry.Entry previous = registry.get(pluginId);
        PluginRegistry.Snapshot snapshot = registry.snapshot();
        Path target = pluginsRoot.resolve(pluginId).resolve(pkg.manifest().version).normalize();
        boolean targetExisted = Files.exists(target);
        boolean installed = false;
        try {
            installer.install(pkg, grants);
            installed = true;
            enable(pluginId);
            if (previous != null && !previous.enabled) disable(pluginId);
        } catch (Throwable failure) {
            // Atomic Registry commits leave both the old entry and running
            // runtime untouched when installation itself fails.
            if (!installed) {
                if (failure instanceof IOException) throw (IOException) failure;
                throw new IOException("plugin installation failed", failure);
            }
            PluginRuntime failed = runtimes.remove(pkg.manifest().id);
            backgroundHandlers.remove(pkg.manifest().id);
            if (failed != null) backgroundBusy.remove(failed);
            syncBackgroundTicker();
            if (failed != null) failed.close();
            if (hostApi instanceof PolicyAwarePluginHostApi) {
                ((PolicyAwarePluginHostApi) hostApi).unregister(pkg.manifest().id);
            }
            boolean registryRestored = false;
            try {
                registry.restore(snapshot);
                registryRestored = true;
            } catch (Throwable rollback) {
                failure.addSuppressed(rollback);
            }
            // Runtime recovery is independent of whether disk rollback succeeded.
            if (previous != null && previous.enabled) {
                try { start(previous); }
                catch (Throwable rollback) { failure.addSuppressed(rollback); }
            }
            if (registryRestored && !targetExisted && target.startsWith(pluginsRoot)) {
                try { PluginInstaller.deleteTree(target); }
                catch (Throwable rollback) { failure.addSuppressed(rollback); }
            }
            if (failure instanceof IOException) throw (IOException) failure;
            throw new IOException("plugin activation failed", failure);
        }
    }

    public synchronized void disable(String pluginId) throws IOException {
        PluginRuntime runtime = runtimes.remove(pluginId);
        backgroundHandlers.remove(pluginId);
        if (runtime != null) backgroundBusy.remove(runtime);
        syncBackgroundTicker();
        if (runtime != null) runtime.close();
        if (hostApi instanceof PolicyAwarePluginHostApi) {
            ((PolicyAwarePluginHostApi) hostApi).unregister(pluginId);
        }
        registry.setEnabled(pluginId, false);
    }

    /** Remove executable package files and registry state. Plugin-scoped settings
     * and encrypted credentials are retained so a reinstall can restore the account;
     * the plugin cannot access them while no runtime is active. */
    public synchronized void remove(String pluginId) throws IOException {
        PluginRegistry.Entry entry = registry.get(pluginId);
        if (entry == null) throw new IllegalArgumentException("unknown plugin " + pluginId);
        PluginRuntime runtime = runtimes.remove(pluginId);
        backgroundHandlers.remove(pluginId);
        if (runtime != null) backgroundBusy.remove(runtime);
        syncBackgroundTicker();
        if (runtime != null) runtime.close();
        if (hostApi instanceof PolicyAwarePluginHostApi) {
            ((PolicyAwarePluginHostApi) hostApi).unregister(pluginId);
        }
        registry.remove(pluginId);
        Path pluginRoot = pluginsRoot.resolve(pluginId).normalize();
        if (!pluginRoot.startsWith(pluginsRoot) || pluginRoot.equals(pluginsRoot)) {
            throw new IOException("plugin removal path is invalid");
        }
        try { PluginInstaller.deleteTree(pluginRoot); }
        catch (IOException error) {
            // Registry removal is authoritative. Leftover inert files cannot be
            // loaded and may be cleaned manually or by a later maintenance pass.
            Logger.warn("inactive plugin files could not be removed for {}: {}",
                    pluginId, error.getMessage());
        }
    }

    public List<PluginManifest> enabledProviders() {
        List<String> order = registry.providerOrder();
        List<PluginManifest> result = new ArrayList<>(order.size());
        for (String id : order) {
            PluginRuntime runtime = runtimes.get(id);
            if (runtime != null) result.add(runtime.manifest());
        }
        return Collections.unmodifiableList(result);
    }

    public CompletableFuture<Object> invoke(String pluginId, String handler,
                                            Map<String, Object> arguments) {
        PluginRuntime runtime = pluginId != null ? runtimes.get(pluginId) : null;
        if (runtime == null) {
            CompletableFuture<Object> failed = new CompletableFuture<>();
            failed.completeExceptionally(new IllegalStateException("plugin is not enabled: " + pluginId));
            return failed;
        }
        return runtime.invoke(handler, arguments);
    }

    public synchronized List<PluginUiContributionRow> uiContributions() {
        List<PluginUiContributionRow> result = new ArrayList<>();
        for (PluginManifest manifest : enabledProviders()) {
            for (PluginManifest.UiContribution item : manifest.ui) {
                PluginUiContributionRow row = new PluginUiContributionRow();
                row.pluginId = manifest.id;
                row.pluginName = manifest.name;
                row.id = item.id;
                row.placement = item.placement;
                        row.label = item.label == null || item.label.isEmpty()
                        ? manifest.name : item.label;
                row.icon = item.icon == null || item.icon.isEmpty() ? "extension" : item.icon;
                result.add(row);
            }
        }
        return Collections.unmodifiableList(result);
    }

    private void start(PluginRegistry.Entry entry) throws IOException {
        Path root = pluginsRoot.resolve(entry.id).resolve(entry.activeVersion).normalize();
        if (!root.startsWith(pluginsRoot) || !Files.isDirectory(root)) {
            throw new IOException("active plugin files are missing");
        }
        verifyInstalledFiles(root, entry);
        Path manifestFile = root.resolve("plugin.json");
        PluginManifest manifest = gson.fromJson(StorageFiles.readUtf8(manifestFile), PluginManifest.class);
        if (manifest == null || !entry.id.equals(manifest.id)
                || !entry.activeVersion.equals(manifest.version)) {
            throw new IOException("installed plugin manifest does not match registry");
        }
        manifest.validate();
        PluginCompatibility.requireCompatible(manifest);
        if (!entry.permissionSet().containsAll(manifest.permissionSet())) {
            throw new SecurityException("plugin requests permissions that were not granted");
        }
        if (hostApi instanceof PolicyAwarePluginHostApi) {
            ((PolicyAwarePluginHostApi) hostApi).register(manifest);
        }
        try {
            PluginRuntime runtime = PluginRuntime.start(root, manifest, hostApi);
            runtimes.put(entry.id, runtime);
            if (manifest.permissionSet().contains(PluginPermission.BACKGROUND_TIMERS)
                    && runtime.hasBackgroundTick()) {
                backgroundHandlers.add(entry.id);
                syncBackgroundTicker();
            }
        } catch (IOException | RuntimeException error) {
            PluginRuntime failed = runtimes.remove(entry.id);
            backgroundHandlers.remove(entry.id);
            if (failed != null) backgroundBusy.remove(failed);
            syncBackgroundTicker();
            if (failed != null) failed.close();
            if (hostApi instanceof PolicyAwarePluginHostApi) {
                ((PolicyAwarePluginHostApi) hostApi).unregister(entry.id);
            }
            throw error;
        }
    }

    /** Re-check the signed/verified file set on every activation. Without this,
     * an added module or modified extracted script would execute after restart
     * even though the original .qplug passed verification. */
    private byte[] verifyInstalledFiles(Path root, PluginRegistry.Entry entry) throws IOException {
        Path receiptFile = root.resolve(".qplayer-install.json");
        if (!Files.isRegularFile(receiptFile)) throw new IOException("plugin install receipt is missing");
        InstallReceipt receipt = gson.fromJson(StorageFiles.readUtf8(receiptFile), InstallReceipt.class);
        if (receipt == null || receipt.schemaVersion != 1 || receipt.hashes == null
                || !entry.packageDigest.equals(receipt.packageDigest) || receipt.hashes.isEmpty()) {
            throw new IOException("plugin install receipt is invalid");
        }
        Set<Path> expected = new LinkedHashSet<>();
        byte[] manifestBytes = null;
        for (Map.Entry<String, String> item : receipt.hashes.entrySet()) {
            try { PluginManifest.requirePackagePath("installed plugin", item.getKey(), null); }
            catch (IllegalArgumentException error) { throw new IOException(error.getMessage(), error); }
            if (item.getValue() == null || !HEX64.matcher(item.getValue()).matches()) {
                throw new IOException("plugin install receipt contains an invalid hash");
            }
            Path file = root.resolve(item.getKey()).normalize();
            if (!file.startsWith(root) || !Files.isRegularFile(file)) {
                throw new IOException("installed plugin integrity check failed: " + item.getKey());
            }
            byte[] fileHash;
            if ("plugin.json".equals(item.getKey())) {
                byte[] bytes = Files.readAllBytes(file);
                fileHash = digestBytes(bytes);
                manifestBytes = bytes;
            } else {
                fileHash = digestFile(file);
            }
            if (!hex(fileHash).equals(item.getValue().toLowerCase(Locale.ROOT))) {
                throw new IOException("installed plugin integrity check failed: " + item.getKey());
            }
            expected.add(file);
        }
        expected.add(receiptFile);
        try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
            for (Path file : (Iterable<Path>) paths.filter(Files::isRegularFile)::iterator) {
                if (!expected.contains(file.normalize())) {
                    throw new IOException("installed plugin contains an unverified file: "
                            + root.relativize(file));
                }
            }
        }
        return manifestBytes;
    }

    private static byte[] digestBytes(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (GeneralSecurityException error) { throw new AssertionError(error); }
    }

    private static byte[] digestFile(Path file) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (GeneralSecurityException error) { throw new AssertionError(error); }
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) >= 0) digest.update(buffer, 0, count);
        }
        return digest.digest();
    }

    private void tickBackgroundPlugins() {
        if (backgroundHandlers.isEmpty()) return;
        for (String pluginId : new ArrayList<>(backgroundHandlers)) {
            PluginRuntime runtime = runtimes.get(pluginId);
            if (runtime == null || !backgroundBusy.add(runtime)) continue;
            runtime.invoke("backgroundTick", Collections.<String, Object>emptyMap(), true)
                    .whenComplete((ignored, error) -> {
                        backgroundBusy.remove(runtime);
                        if (error != null) Logger.warn("plugin {} background tick failed: {}",
                                pluginId, error.getMessage());
                    });
        }
    }

    

    private static final class InstallReceipt {
        int schemaVersion;
        String packageDigest = "";
        Map<String, String> hashes;
    }

    @Override public synchronized void close() {
        if (backgroundTicker != null) {
            backgroundTicker.cancel(false);
            backgroundTicker = null;
        }
        background.shutdownNow();
        backgroundHandlers.clear();
        backgroundBusy.clear();
        for (Map.Entry<String, PluginRuntime> item : runtimes.entrySet()) {
            item.getValue().close();
            if (hostApi instanceof PolicyAwarePluginHostApi) {
                ((PolicyAwarePluginHostApi) hostApi).unregister(item.getKey());
            }
        }
        runtimes.clear();
    }
}
