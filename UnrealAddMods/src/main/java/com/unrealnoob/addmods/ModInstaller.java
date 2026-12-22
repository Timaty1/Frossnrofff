package com.unrealnoob.addmods;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * Скачивание мода с Modrinth (вместе с обязательными зависимостями) в папку mods
 * и попытка подгрузить его без перезапуска. Не зависит от классов Minecraft;
 * вызывается из фонового потока.
 */
final class ModInstaller {

    enum State { LOADED, SAVED, FAILED }

    record Result(State state, String message) {
    }

    private static final Object INDEX_LOCK = new Object();

    private ModInstaller() {
    }

    static String gameVersion() {
        return FabricLoader.getInstance().getModContainer("minecraft")
                .map(c -> c.getMetadata().getVersion().getFriendlyString())
                .orElse("1.21.11");
    }

    static Path modsDir() throws IOException {
        Path dir = FabricLoader.getInstance().getGameDir().resolve("mods");
        Files.createDirectories(dir);
        return dir;
    }

    /**
     * @param mainThread исполнитель клиентского потока: подгрузка entrypoint'ов должна идти в нём
     */
    static Result install(ModrinthApi.Project project, Executor mainThread) {
        try {
            String gv = gameVersion();
            Path mods = modsDir();

            // 1. План: зависимости раньше самого мода.
            Map<String, ModrinthApi.Version> plan = new LinkedHashMap<>();
            ModrinthApi.Version main = ModrinthApi.latestVersion(project.id(), gv);
            collect(main, gv, plan, 0);

            // 2. Скачиваем.
            List<Path> files = new ArrayList<>();
            for (ModrinthApi.Version v : plan.values()) {
                files.add(download(v, mods, project.id().equals(v.projectId()) ? project : null));
            }

            // 3. Подгружаем вживую (в том же порядке: сначала зависимости).
            boolean allLoaded = true;
            String note = "";
            for (Path file : files) {
                HotLoader.Outcome out = CompletableFuture
                        .supplyAsync(() -> HotLoader.load(file), mainThread)
                        .get(60, TimeUnit.SECONDS);
                if (out.state() != HotLoader.State.LOADED) {
                    allLoaded = false;
                    note = out.message();
                }
            }
            return allLoaded
                    ? new Result(State.LOADED, project.title() + ": loaded")
                    : new Result(State.SAVED, project.title() + ": saved, " + note);
        } catch (Exception e) {
            UnrealAddModsClient.LOGGER.warn("[AddMods] install failed for {}", project.title(), e);
            return new Result(State.FAILED, project.title() + ": " + e.getMessage());
        }
    }

    private static void collect(ModrinthApi.Version v, String gv, Map<String, ModrinthApi.Version> plan, int depth)
            throws IOException {
        if (depth > 6 || plan.containsKey(v.projectId())) {
            return;
        }
        for (ModrinthApi.Dependency dep : v.required()) {
            if (ModrinthApi.FABRIC_API_PROJECT.equals(dep.projectId())) {
                continue;
            }
            ModrinthApi.Version depVersion;
            if (!dep.versionId().isEmpty()) {
                depVersion = ModrinthApi.versionById(dep.versionId());
            } else {
                depVersion = ModrinthApi.latestVersion(dep.projectId(), gv);
            }
            if (ModrinthApi.FABRIC_API_PROJECT.equals(depVersion.projectId())) {
                continue;
            }
            collect(depVersion, gv, plan, depth + 1);
        }
        plan.put(v.projectId(), v);
    }

    private static Path download(ModrinthApi.Version v, Path mods, ModrinthApi.Project project) throws IOException {
        String name = Path.of(v.file().name()).getFileName().toString();
        if (!name.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            throw new IOException("Unexpected file name " + name);
        }
        Path target = mods.resolve(name);
        Path part = mods.resolve(name + ".part");

        if (Files.isRegularFile(target) && sha512Matches(target, v.file().sha512())) {
            remember(v, project, name);
            return target;
        }

        MessageDigest digest = sha512();
        HttpURLConnection c = ModrinthApi.open(v.file().url());
        try {
            if (c.getResponseCode() != 200) {
                throw new IOException("Download HTTP " + c.getResponseCode());
            }
            try (InputStream in = c.getInputStream(); OutputStream out = Files.newOutputStream(part)) {
                byte[] buf = new byte[64 * 1024];
                int read;
                while ((read = in.read(buf)) > 0) {
                    digest.update(buf, 0, read);
                    out.write(buf, 0, read);
                }
            }
        } catch (IOException e) {
            Files.deleteIfExists(part);
            throw e;
        } finally {
            c.disconnect();
        }

        String actual = hex(digest.digest());
        if (!v.file().sha512().isEmpty() && !actual.equalsIgnoreCase(v.file().sha512())) {
            Files.deleteIfExists(part);
            throw new IOException("Checksum mismatch for " + name);
        }

        removeOldFile(v.projectId(), name, mods);
        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        remember(v, project, name);
        return target;
    }

    // ---- индекс установленных через «Add mods» (чтобы при обновлении не плодить дубли одного мода) ----

    private static Path indexFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("unrealnoob_addmods.json");
    }

    private static JsonObject readIndex() {
        try {
            Path f = indexFile();
            if (Files.isRegularFile(f)) {
                JsonElement e = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8));
                if (e.isJsonObject()) {
                    return e.getAsJsonObject();
                }
            }
        } catch (Exception ignored) {
        }
        return new JsonObject();
    }

    private static void remember(ModrinthApi.Version v, ModrinthApi.Project project, String fileName) {
        synchronized (INDEX_LOCK) {
            try {
                JsonObject index = readIndex();
                JsonObject entry = new JsonObject();
                entry.addProperty("file", fileName);
                if (project != null) {
                    entry.addProperty("title", project.title());
                }
                index.add(v.projectId(), entry);
                Files.createDirectories(indexFile().getParent());
                Files.writeString(indexFile(), index.toString(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                UnrealAddModsClient.LOGGER.warn("[AddMods] cannot write index", e);
            }
        }
    }

    /** Если этот проект уже ставили, удаляем его прежний jar (другая версия), чтобы Fabric не ругался на дубль id. */
    private static void removeOldFile(String projectId, String newName, Path mods) {
        synchronized (INDEX_LOCK) {
            JsonObject entry = readIndex().has(projectId) && readIndex().get(projectId).isJsonObject()
                    ? readIndex().getAsJsonObject(projectId) : null;
            if (entry == null || !entry.has("file")) {
                return;
            }
            String old = entry.get("file").getAsString();
            if (!old.equals(newName)) {
                try {
                    Files.deleteIfExists(mods.resolve(Path.of(old).getFileName().toString()));
                } catch (IOException e) {
                    UnrealAddModsClient.LOGGER.warn("[AddMods] cannot remove old file {}", old, e);
                }
            }
        }
    }

    /** true, если проект уже есть в индексе «Add mods» и его файл на месте. */
    static boolean isInstalled(String projectId) {
        JsonObject index = readIndex();
        if (!index.has(projectId) || !index.get(projectId).isJsonObject()) {
            return false;
        }
        JsonObject entry = index.getAsJsonObject(projectId);
        if (!entry.has("file")) {
            return false;
        }
        try {
            return Files.isRegularFile(modsDir().resolve(Path.of(entry.get("file").getAsString()).getFileName().toString()));
        } catch (IOException e) {
            return false;
        }
    }

    // ---- хэши ----

    private static boolean sha512Matches(Path file, String expected) {
        if (expected == null || expected.isEmpty()) {
            return false;
        }
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = sha512();
            byte[] buf = new byte[64 * 1024];
            int read;
            while ((read = in.read(buf)) > 0) {
                digest.update(buf, 0, read);
            }
            return hex(digest.digest()).equalsIgnoreCase(expected);
        } catch (IOException e) {
            return false;
        }
    }

    private static MessageDigest sha512() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-512");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
