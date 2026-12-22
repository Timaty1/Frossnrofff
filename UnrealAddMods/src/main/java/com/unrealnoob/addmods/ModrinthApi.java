package com.unrealnoob.addmods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Минимальный клиент Modrinth API v2 на HttpURLConnection
 * (java.net.http в урезанных Android-JRE может отсутствовать).
 * Не зависит от классов Minecraft.
 */
final class ModrinthApi {

    static final String BASE = "https://api.modrinth.com/v2";
    static final String USER_AGENT = "UnrealNoob/AddMods/1.0 (UnrealNoob Launcher)";
    /** Fabric API ставит лаунчер сам, его как зависимость не докачиваем. */
    static final String FABRIC_API_PROJECT = "P7dR8mSH";

    record Project(String id, String slug, String title, String author, String description, long downloads) {
    }

    record SearchResult(List<Project> hits, int total) {
    }

    record FileInfo(String name, String url, String sha512, long size) {
    }

    record Dependency(String projectId, String versionId) {
    }

    record Version(String id, String projectId, String name, FileInfo file, List<Dependency> required) {
    }

    private ModrinthApi() {
    }

    static SearchResult search(String query, int offset, int limit, String gameVersion) throws IOException {
        String facets = "[[\"project_type:mod\"],[\"categories:fabric\"],[\"versions:" + gameVersion + "\"],"
                + "[\"client_side:required\",\"client_side:optional\"]]";
        String index = query == null || query.isBlank() ? "downloads" : "relevance";
        String url = BASE + "/search?query=" + enc(query == null ? "" : query.trim())
                + "&facets=" + enc(facets)
                + "&limit=" + limit
                + "&offset=" + offset
                + "&index=" + index;
        JsonObject root = getJson(url).getAsJsonObject();
        List<Project> hits = new ArrayList<>();
        JsonArray array = root.getAsJsonArray("hits");
        if (array != null) {
            for (JsonElement el : array) {
                JsonObject o = el.getAsJsonObject();
                hits.add(new Project(
                        str(o, "project_id"),
                        str(o, "slug"),
                        str(o, "title"),
                        str(o, "author"),
                        str(o, "description"),
                        lng(o, "downloads")));
            }
        }
        return new SearchResult(hits, (int) lng(root, "total_hits"));
    }

    /** Самая свежая версия проекта под Fabric и нужную версию игры (релиз важнее беты). */
    static Version latestVersion(String projectId, String gameVersion) throws IOException {
        String url = BASE + "/project/" + enc(projectId) + "/version"
                + "?loaders=" + enc("[\"fabric\"]")
                + "&game_versions=" + enc("[\"" + gameVersion + "\"]");
        JsonArray array = getJson(url).getAsJsonArray();
        JsonObject best = null;
        for (JsonElement el : array) {
            JsonObject o = el.getAsJsonObject();
            if ("release".equals(str(o, "version_type"))) {
                best = o;
                break;
            }
            if (best == null) {
                best = o;
            }
        }
        if (best == null) {
            throw new IOException("No Fabric build for Minecraft " + gameVersion);
        }
        return parseVersion(best);
    }

    static Version versionById(String versionId) throws IOException {
        return parseVersion(getJson(BASE + "/version/" + enc(versionId)).getAsJsonObject());
    }

    private static Version parseVersion(JsonObject o) throws IOException {
        JsonObject chosen = null;
        JsonArray files = o.getAsJsonArray("files");
        if (files != null) {
            for (JsonElement el : files) {
                JsonObject f = el.getAsJsonObject();
                String name = str(f, "filename");
                if (!name.toLowerCase().endsWith(".jar")) {
                    continue;
                }
                if (chosen == null || (f.has("primary") && f.get("primary").getAsBoolean())) {
                    chosen = f;
                }
            }
        }
        if (chosen == null) {
            throw new IOException("Version has no .jar file");
        }
        String sha512 = "";
        if (chosen.has("hashes") && chosen.get("hashes").isJsonObject()) {
            sha512 = str(chosen.getAsJsonObject("hashes"), "sha512");
        }
        FileInfo file = new FileInfo(str(chosen, "filename"), str(chosen, "url"), sha512, lng(chosen, "size"));

        List<Dependency> required = new ArrayList<>();
        JsonArray deps = o.getAsJsonArray("dependencies");
        if (deps != null) {
            for (JsonElement el : deps) {
                JsonObject d = el.getAsJsonObject();
                if (!"required".equals(str(d, "dependency_type"))) {
                    continue;
                }
                String pid = str(d, "project_id");
                String vid = str(d, "version_id");
                if (!pid.isEmpty() || !vid.isEmpty()) {
                    required.add(new Dependency(pid, vid));
                }
            }
        }
        return new Version(str(o, "id"), str(o, "project_id"), str(o, "name"), file, required);
    }

    static JsonElement getJson(String url) throws IOException {
        HttpURLConnection c = open(url);
        try {
            int code = c.getResponseCode();
            if (code != 200) {
                throw new IOException("Modrinth HTTP " + code);
            }
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                in.transferTo(out);
                return JsonParser.parseString(out.toString(StandardCharsets.UTF_8));
            }
        } finally {
            c.disconnect();
        }
    }

    static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
        c.setRequestProperty("User-Agent", USER_AGENT);
        c.setRequestProperty("Accept", "application/json");
        c.setConnectTimeout(15_000);
        c.setReadTimeout(30_000);
        c.setInstanceFollowRedirects(true);
        return c;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? "" : e.getAsString();
    }

    private static long lng(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? 0L : e.getAsLong();
    }
}
