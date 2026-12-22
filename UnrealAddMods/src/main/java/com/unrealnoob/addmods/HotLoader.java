package com.unrealnoob.addmods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Подгрузка Fabric-мода в уже запущенную игру.
 * <p>
 * Что делает: проверяет jar, добавляет его в загрузчик классов Knot
 * ({@code FabricLauncher.addToClassPath}) и вызывает его entrypoint'ы main/client.
 * <p>
 * Чего НЕ может (это ограничения самого Fabric, а не лаунчера): применять mixin к уже загруженным
 * классам, ресурсы мода (assets/data), access widener, вложенные jar, регистрацию в замороженных
 * реестрах. Такие моды не подгружаются «вживую»: они уже лежат в папке mods и включатся при
 * следующем запуске игры. Проверка идёт до любых действий, поэтому игра не остаётся в
 * полусломанном состоянии.
 */
final class HotLoader {

    enum State { LOADED, NEEDS_RESTART }

    record Outcome(State state, String message) {
        static Outcome loaded(String m) {
            return new Outcome(State.LOADED, m);
        }

        static Outcome restart(String m) {
            return new Outcome(State.NEEDS_RESTART, m);
        }
    }

    /** id модов, подгруженных в этой сессии (FabricLoader о них не знает). */
    private static final Set<String> HOT_LOADED = Collections.synchronizedSet(new HashSet<>());

    private static final Set<String> BUILTIN_DEPS = Set.of("minecraft", "java", "fabricloader", "fabric-api",
            "fabric", "fabric-api-base");

    private HotLoader() {
    }

    static boolean isHotLoaded(String modId) {
        return HOT_LOADED.contains(modId);
    }

    /** Должно вызываться из клиентского (главного) потока игры. */
    static Outcome load(Path jar) {
        JsonObject meta;
        List<String> entrypoints = new ArrayList<>();
        try {
            Verdict verdict = inspect(jar, entrypoints);
            if (verdict.reason != null) {
                return Outcome.restart(verdict.reason);
            }
            meta = verdict.meta;
        } catch (IOException | RuntimeException e) {
            return Outcome.restart("cannot read jar: " + e.getMessage());
        }

        String id = meta.get("id").getAsString();
        if (FabricLoader.getInstance().isModLoaded(id) || HOT_LOADED.contains(id)) {
            return Outcome.restart("already loaded, update applies after restart");
        }

        try {
            ClassLoader target = addToClassPath(jar);
            for (String name : entrypoints) {
                Class<?> type = Class.forName(name, true, target);
                Object instance = type.getDeclaredConstructor().newInstance();
                if (instance instanceof ModInitializer main) {
                    main.onInitialize();
                } else if (instance instanceof ClientModInitializer client) {
                    client.onInitializeClient();
                } else {
                    return Outcome.restart("unsupported entrypoint " + name);
                }
            }
        } catch (Throwable t) {
            UnrealAddModsClient.LOGGER.warn("[AddMods] live load failed for {}", jar.getFileName(), t);
            Throwable root = t;
            while (root.getCause() != null) {
                root = root.getCause();
            }
            return Outcome.restart("live start failed (" + root.getClass().getSimpleName() + "), will load on restart");
        }
        HOT_LOADED.add(id);
        return Outcome.loaded("active now");
    }

    private record Verdict(JsonObject meta, String reason) {
    }

    private static Verdict inspect(Path jar, List<String> entrypointsOut) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry metaEntry = zip.getEntry("fabric.mod.json");
            if (metaEntry == null) {
                return new Verdict(null, "not a Fabric mod");
            }
            JsonObject meta;
            try (Reader reader = new InputStreamReader(zip.getInputStream(metaEntry), StandardCharsets.UTF_8)) {
                meta = JsonParser.parseReader(reader).getAsJsonObject();
            }
            if (!meta.has("id")) {
                return new Verdict(null, "fabric.mod.json has no id");
            }
            String env = meta.has("environment") ? meta.get("environment").getAsString() : "*";
            if ("server".equals(env)) {
                return new Verdict(null, "server-side mod, nothing to load");
            }
            if (nonEmpty(meta, "mixins")) {
                return new Verdict(null, "uses mixins, needs restart");
            }
            if (nonEmpty(meta, "jars")) {
                return new Verdict(null, "bundles nested mods, needs restart");
            }
            if (meta.has("accessWidener") && !meta.get("accessWidener").isJsonNull()) {
                return new Verdict(null, "uses access widener, needs restart");
            }
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String n = entries.nextElement().getName();
                if (n.startsWith("assets/") || n.startsWith("data/")) {
                    return new Verdict(null, "has resources, needs restart");
                }
            }
            if (meta.has("depends") && meta.get("depends").isJsonObject()) {
                for (String dep : meta.getAsJsonObject("depends").keySet()) {
                    if (BUILTIN_DEPS.contains(dep)) {
                        continue;
                    }
                    if (!FabricLoader.getInstance().isModLoaded(dep) && !HOT_LOADED.contains(dep)) {
                        return new Verdict(null, "needs " + dep + " first, restart");
                    }
                }
            }
            for (String key : new String[]{"main", "client"}) {
                if (!meta.has("entrypoints") || !meta.getAsJsonObject("entrypoints").has(key)) {
                    continue;
                }
                JsonArray list = meta.getAsJsonObject("entrypoints").getAsJsonArray(key);
                for (JsonElement el : list) {
                    String value;
                    if (el.isJsonObject()) {
                        JsonObject o = el.getAsJsonObject();
                        if (o.has("adapter") && !"default".equals(o.get("adapter").getAsString())) {
                            return new Verdict(null, "custom language adapter, needs restart");
                        }
                        value = o.get("value").getAsString();
                    } else {
                        value = el.getAsString();
                    }
                    if (value.contains("::")) {
                        return new Verdict(null, "method entrypoint, needs restart");
                    }
                    entrypointsOut.add(value);
                }
            }
            if (entrypointsOut.isEmpty()) {
                return new Verdict(null, "no entrypoints, needs restart");
            }
            return new Verdict(meta, null);
        }
    }

    private static boolean nonEmpty(JsonObject o, String key) {
        if (!o.has(key) || o.get(key).isJsonNull()) {
            return false;
        }
        JsonElement e = o.get(key);
        if (e.isJsonArray()) {
            return !e.getAsJsonArray().isEmpty();
        }
        return true;
    }

    /** FabricLauncherBase.getLauncher().addToClassPath(jar); возвращает целевой загрузчик классов. */
    private static ClassLoader addToClassPath(Path jar) throws ReflectiveOperationException {
        Class<?> base = Class.forName("net.fabricmc.loader.impl.launch.FabricLauncherBase");
        Class<?> iface = Class.forName("net.fabricmc.loader.impl.launch.FabricLauncher");
        Object launcher = base.getMethod("getLauncher").invoke(null);
        Method add = iface.getMethod("addToClassPath", Path.class, String[].class);
        add.invoke(launcher, jar, new String[0]);
        Method target = iface.getMethod("getTargetClassLoader");
        return (ClassLoader) target.invoke(launcher);
    }
}
