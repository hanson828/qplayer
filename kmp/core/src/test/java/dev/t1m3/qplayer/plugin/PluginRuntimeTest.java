package dev.t1m3.qplayer.plugin;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class PluginRuntimeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void executesHandlersWithoutJavaGlobals() throws Exception {
        Files.write(temporary.getRoot().toPath().resolve("main.js"), (
                "module.exports = { handlers: {\n"
                + " echo: function(arg) { return { value: arg.value, javaType: typeof java }; }\n"
                + "} };\n").getBytes(StandardCharsets.UTF_8));
        try (PluginRuntime runtime = PluginRuntime.start(
                temporary.getRoot().toPath(), manifest(), noOpHost())) {
            Object raw = runtime.invoke("echo", Collections.<String, Object>singletonMap("value", 12))
                    .get(2, TimeUnit.SECONDS);
            Map<?, ?> result = (Map<?, ?>) raw;
            assertEquals("undefined", result.get("javaType"));
        }
    }


    @Test
    public void rejectsUndeclaredPrivilegedHostMethod() throws Exception {
        Files.write(temporary.getRoot().toPath().resolve("main.js"), (
                "module.exports = { handlers: {\n"
                + " load: function() { return qplayer.call('http.request', {}); }\n"
                + "} };\n").getBytes(StandardCharsets.UTF_8));
        try (PluginRuntime runtime = PluginRuntime.start(
                temporary.getRoot().toPath(), manifest(), noOpHost())) {
            java.util.concurrent.ExecutionException error = assertThrows(
                    java.util.concurrent.ExecutionException.class,
                    () -> runtime.invoke("load", Collections.emptyMap())
                            .get(2, TimeUnit.SECONDS));
            assertEquals(PluginExecutionException.class, error.getCause().getClass());
        }
    }


    @Test
    public void hostListsAreRealJavascriptArrays() throws Exception {
        Files.write(temporary.getRoot().toPath().resolve("main.js"), (
                "module.exports = { handlers: {\n"
                + " map: function(arg) { return arg.values.map(function(v) { return v * 2; }); }\n"
                + "} };\n").getBytes(StandardCharsets.UTF_8));
        try (PluginRuntime runtime = PluginRuntime.start(
                temporary.getRoot().toPath(), manifest(), noOpHost())) {
            Object result = runtime.invoke("map", Collections.<String, Object>singletonMap(
                    "values", Arrays.asList(2, 3))).get(2, TimeUnit.SECONDS);
            java.util.List<?> values = (java.util.List<?>) result;
            assertEquals(4, ((Number) values.get(0)).intValue());
            assertEquals(6, ((Number) values.get(1)).intValue());
        }
    }

    @Test
    public void rejectsCyclicPluginResults() throws Exception {
        Files.write(temporary.getRoot().toPath().resolve("main.js"), (
                "module.exports = { handlers: {\n"
                + " cycle: function() { var value = {}; value.self = value; return value; }\n"
                + "} };\n").getBytes(StandardCharsets.UTF_8));
        try (PluginRuntime runtime = PluginRuntime.start(
                temporary.getRoot().toPath(), manifest(), noOpHost())) {
            java.util.concurrent.ExecutionException error = assertThrows(
                    java.util.concurrent.ExecutionException.class,
                    () -> runtime.invoke("cycle", Collections.emptyMap())
                            .get(2, TimeUnit.SECONDS));
            assertEquals(PluginExecutionException.class, error.getCause().getClass());
        }
    }

    @Test
    public void rejectsNonFinitePluginNumbers() throws Exception {
        Files.write(temporary.getRoot().toPath().resolve("main.js"), (
                "module.exports = { handlers: { bad: function() { return {value: NaN}; } } };\n")
                .getBytes(StandardCharsets.UTF_8));
        try (PluginRuntime runtime = PluginRuntime.start(
                temporary.getRoot().toPath(), manifest(), noOpHost())) {
            java.util.concurrent.ExecutionException error = assertThrows(
                    java.util.concurrent.ExecutionException.class,
                    () -> runtime.invoke("bad", Collections.emptyMap())
                            .get(2, TimeUnit.SECONDS));
            assertEquals(PluginExecutionException.class, error.getCause().getClass());
        }
    }


    @Test
    public void acceptsThousandsOfSongLikeResults() throws Exception {
        Files.write(temporary.getRoot().toPath().resolve("main.js"), (
                "module.exports = { handlers: {\n"
                + " songs: function() {\n"
                + "   var out = [];\n"
                + "   for (var i = 0; i < 4000; i++) {\n"
                + "     out.push({id: String(i), title: 't' + i,\n"
                + "       artists: [{id: '1', name: 'a'}],\n"
                + "       album: {id: '2', name: 'b'}, durationMs: 1000, playable: true});\n"
                + "   }\n"
                + "   return {songs: out};\n"
                + " }\n"
                + "} };\n").getBytes(StandardCharsets.UTF_8));
        try (PluginRuntime runtime = PluginRuntime.start(
                temporary.getRoot().toPath(), manifest(), noOpHost())) {
            Map<?, ?> result = (Map<?, ?>) runtime.invoke("songs", Collections.emptyMap())
                    .get(30, TimeUnit.SECONDS);
            java.util.List<?> songs = (java.util.List<?>) result.get("songs");
            assertEquals(4000, songs.size());
            Map<?, ?> first = (Map<?, ?>) songs.get(0);
            assertEquals("0", first.get("id"));
        }
    }

    @Test
    public void discardResultSkipsConvertingReturnedTrees() throws Exception {
        Files.write(temporary.getRoot().toPath().resolve("main.js"), (
                "module.exports = { handlers: {\n"
                + " tick: function() {\n"
                + "   var body = [];\n"
                + "   for (var i = 0; i < 32; i++) body.push({type: 'text', text: 'n' + i});\n"
                + "   return {title: 'x', body: body};\n"
                + " }\n"
                + "} };\n").getBytes(StandardCharsets.UTF_8));
        try (PluginRuntime runtime = PluginRuntime.start(
                temporary.getRoot().toPath(), manifest(), noOpHost())) {
            Object discarded = runtime.invoke("tick", Collections.emptyMap(), true)
                    .get(2, TimeUnit.SECONDS);
            assertEquals(null, discarded);
            Map<?, ?> kept = (Map<?, ?>) runtime.invoke("tick", Collections.emptyMap())
                    .get(2, TimeUnit.SECONDS);
            assertEquals("x", kept.get("title"));
            assertEquals(32, ((java.util.List<?>) kept.get("body")).size());
        }
    }

    @Test
    public void rejectsAdvertisedCapabilitiesWithoutHandlers() throws Exception {
        Files.write(temporary.getRoot().toPath().resolve("main.js"),
                "module.exports = { handlers: {} };\n".getBytes(StandardCharsets.UTF_8));
        PluginManifest manifest = manifest();
        manifest.capabilities = Collections.singletonList("searchSongs");
        assertThrows(PluginExecutionException.class,
                () -> PluginRuntime.start(temporary.getRoot().toPath(), manifest, noOpHost()));
    }

    @Test(timeout = 5_000)
    public void asyncPromiseResolvingToInvalidValueFailsImmediatelyWithoutDroppingMicrotasks() throws Exception {
        Files.write(temporary.getRoot().toPath().resolve("main.js"), (
                "module.exports = { handlers: {\n"
                + " badAsync: function() {\n"
                + "   return qplayer.call('storage.get', {key: 'k'}).then(function() { return { value: NaN }; });\n"
                + " },\n"
                + " ok: function() { return 'alive'; }\n"
                + "} };\n").getBytes(StandardCharsets.UTF_8));
        PluginHostApi asyncHost = (pluginId, method, arguments) ->
                CompletableFuture.supplyAsync(() -> "ok");
        try (PluginRuntime runtime = PluginRuntime.start(
                temporary.getRoot().toPath(), manifest(), asyncHost)) {
            java.util.concurrent.ExecutionException error = assertThrows(
                    java.util.concurrent.ExecutionException.class,
                    () -> runtime.invoke("badAsync", Collections.emptyMap()).get(2, TimeUnit.SECONDS));
            assertEquals(PluginExecutionException.class, error.getCause().getClass());
            assertEquals("alive", runtime.invoke("ok", Collections.emptyMap()).get(2, TimeUnit.SECONDS));
        }
    }

    @Test(timeout = 5_000)
    public void closingRuntimeFailsPendingAsyncCallsImmediately() throws Exception {
        Files.write(temporary.getRoot().toPath().resolve("main.js"), (
                "module.exports = { handlers: {\n"
                + " hang: function() { return qplayer.call('storage.get', {key: 'k'}); }\n"
                + "} };\n").getBytes(StandardCharsets.UTF_8));
        CompletableFuture<Object> never = new CompletableFuture<>();
        PluginRuntime runtime = PluginRuntime.start(
                temporary.getRoot().toPath(), manifest(), (pluginId, method, arguments) -> never);
        CompletableFuture<Object> call = runtime.invoke("hang", Collections.emptyMap());
        runtime.close();
        java.util.concurrent.ExecutionException error = assertThrows(
                java.util.concurrent.ExecutionException.class,
                () -> call.get(2, TimeUnit.SECONDS));
        assertEquals(IllegalStateException.class, error.getCause().getClass());
    }

    @Test
    public void sparseArraysConvertHolesToNullInsteadOfLeakingNotFound() throws Exception {
        Files.write(temporary.getRoot().toPath().resolve("main.js"), (
                "module.exports = { handlers: {\n"
                + " sparse: function() { var a = []; a[0] = 1; a[2] = 3; return a; }\n"
                + "} };\n").getBytes(StandardCharsets.UTF_8));
        try (PluginRuntime runtime = PluginRuntime.start(
                temporary.getRoot().toPath(), manifest(), noOpHost())) {
            java.util.List<?> list = (java.util.List<?>) runtime.invoke("sparse", Collections.emptyMap())
                    .get(2, TimeUnit.SECONDS);
            assertEquals(3, list.size());
            assertEquals(1, ((Number) list.get(0)).intValue());
            assertEquals(null, list.get(1));
            assertEquals(3, ((Number) list.get(2)).intValue());
        }
    }

    @Test(timeout = 5_000)
    public void numericStringMapKeysAndAsyncPromisePermissionErrorsWork() throws Exception {
        Files.write(temporary.getRoot().toPath().resolve("main.js"), (
                "module.exports = { handlers: {\n"
                + " readKeys: function(arg) { return { a: arg.m['0'], b: arg.m['12345'], c: arg.m[0] }; },\n"
                + " asyncDenied: function() {\n"
                + "   return qplayer.call('storage.get', {key: 'k'}).then(function() {\n"
                + "     return qplayer.call('http.request', {});\n"
                + "   });\n"
                + " }\n"
                + "} };\n").getBytes(StandardCharsets.UTF_8));
        PluginHostApi asyncHost = (pluginId, method, arguments) ->
                CompletableFuture.supplyAsync(() -> "ok");
        try (PluginRuntime runtime = PluginRuntime.start(
                temporary.getRoot().toPath(), manifest(), asyncHost)) {
            Map<String, Object> numMap = new java.util.LinkedHashMap<>();
            numMap.put("0", "zero");
            numMap.put("12345", "many");
            Map<?, ?> read = (Map<?, ?>) runtime.invoke("readKeys",
                    Collections.<String, Object>singletonMap("m", numMap)).get(2, TimeUnit.SECONDS);
            assertEquals("zero", read.get("a"));
            assertEquals("many", read.get("b"));
            assertEquals("zero", read.get("c"));

            java.util.concurrent.ExecutionException error = assertThrows(
                    java.util.concurrent.ExecutionException.class,
                    () -> runtime.invoke("asyncDenied", Collections.emptyMap()).get(2, TimeUnit.SECONDS));
            assertEquals(PluginExecutionException.class, error.getCause().getClass());
        }
    }

    private static PluginManifest manifest() {
        PluginManifest manifest = new PluginManifest();
        manifest.schemaVersion = 1;
        manifest.id = "test-source";
        manifest.name = "Test Source";
        manifest.version = "1.0.0";
        manifest.apiVersion = "1.0";
        manifest.entry = "main.js";
        manifest.capabilities = Collections.emptyList();
        return manifest;
    }

    private static PluginHostApi noOpHost() {
        return (pluginId, method, arguments) -> CompletableFuture.completedFuture(null);
    }
}
