package app.modsopener;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Minimal CurseForge REST client (Minecraft Bedrock). The API key is supplied by the user. */
class CurseForge {
    static final String BASE = "https://api.curseforge.com";

    static class HttpError extends IOException {
        final int code;
        final String body;

        HttpError(int code, String body) {
            super("HTTP " + code);
            this.code = code;
            this.body = body == null ? "" : body;
        }
    }

    interface Progress {
        void on(int percent);
    }

    private final String key;
    private final SharedPreferences prefs;

    CurseForge(String key, SharedPreferences prefs) {
        this.key = key;
        this.prefs = prefs;
    }

    private HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "ModVault/1.0 (Android)");
        if (url.startsWith(BASE) || url.contains("forgecdn.net")) c.setRequestProperty("x-api-key", key);
        return c;
    }

    private static String errorBody(HttpURLConnection c) {
        try (InputStream in = c.getErrorStream()) {
            if (in == null) return "";
            byte[] b = new byte[300];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, StandardCharsets.UTF_8).replaceAll("\\s+", " ") : "";
        } catch (Exception e) {
            return "";
        }
    }

    JSONObject get(String path) throws Exception {
        HttpURLConnection c = open(BASE + path);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new HttpError(code, errorBody(c));
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] b = new byte[16384];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
                return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            c.disconnect();
        }
    }

    long gameId() throws Exception {
        long cached = prefs.getLong("cf_game", 0);
        if (cached > 0) return cached;
        JSONArray games = get("/v1/games?pageSize=50").getJSONArray("data");
        long found = 0;
        for (int i = 0; i < games.length(); i++) {
            JSONObject g = games.getJSONObject(i);
            String slug = g.optString("slug", "").toLowerCase();
            String name = g.optString("name", "").toLowerCase();
            if (slug.equals("minecraft-bedrock") || name.equals("minecraft bedrock")) {
                found = g.getLong("id");
                break;
            }
            if (found == 0 && name.contains("bedrock")) found = g.getLong("id");
        }
        if (found == 0) throw new IOException("game_not_found");
        prefs.edit().putLong("cf_game", found).apply();
        return found;
    }

    JSONArray classes() throws Exception {
        JSONArray data = get("/v1/categories?gameId=" + gameId() + "&classesOnly=true").getJSONArray("data");
        JSONArray out = new JSONArray();
        for (int i = 0; i < data.length(); i++) {
            JSONObject c = data.getJSONObject(i);
            JSONObject o = new JSONObject();
            o.put("id", c.getLong("id"));
            o.put("name", c.optString("name"));
            out.put(o);
        }
        return out;
    }

    private static String str(JSONObject o, String k) {
        return o == null || o.isNull(k) ? "" : o.optString(k, "");
    }

    JSONObject search(String q, long classId, int page) throws Exception {
        StringBuilder p = new StringBuilder("/v1/mods/search?gameId=" + gameId());
        if (classId > 0) p.append("&classId=").append(classId);
        if (q != null && !q.trim().isEmpty())
            p.append("&searchFilter=").append(URLEncoder.encode(q.trim(), "UTF-8"));
        p.append("&sortField=2&sortOrder=desc&pageSize=20&index=").append(page * 20);
        JSONObject res = get(p.toString());
        JSONArray data = res.getJSONArray("data");
        JSONArray out = new JSONArray();
        for (int i = 0; i < data.length(); i++) {
            JSONObject m = data.getJSONObject(i);
            JSONObject o = new JSONObject();
            o.put("id", m.getLong("id"));
            o.put("name", str(m, "name"));
            o.put("summary", str(m, "summary"));
            o.put("downloads", m.optLong("downloadCount"));
            JSONObject logo = m.optJSONObject("logo");
            o.put("icon", str(logo, "thumbnailUrl"));
            JSONArray au = m.optJSONArray("authors");
            o.put("author", au != null && au.length() > 0 ? str(au.optJSONObject(0), "name") : "");
            JSONObject links = m.optJSONObject("links");
            o.put("web", str(links, "websiteUrl"));
            JSONArray lf = m.optJSONArray("latestFiles");
            JSONObject best = null;
            if (lf != null) {
                for (int j = 0; j < lf.length(); j++) {
                    JSONObject f = lf.getJSONObject(j);
                    if (best == null || f.optLong("id") > best.optLong("id")) best = f;
                }
            }
            if (best != null) {
                JSONObject f = new JSONObject();
                f.put("id", best.optLong("id"));
                f.put("name", str(best, "fileName"));
                f.put("size", best.optLong("fileLength"));
                f.put("url", str(best, "downloadUrl"));
                o.put("file", f);
            }
            JSONArray ss = m.optJSONArray("screenshots");
            JSONArray shots = new JSONArray();
            if (ss != null) {
                for (int j = 0; j < ss.length() && shots.length() < 6; j++) {
                    String u = str(ss.getJSONObject(j), "url");
                    if (!u.isEmpty()) shots.put(u);
                }
            }
            o.put("shots", shots);
            out.put(o);
        }
        JSONObject r = new JSONObject();
        r.put("data", out);
        JSONObject pg = res.optJSONObject("pagination");
        r.put("total", pg == null ? out.length() : pg.optLong("totalCount"));
        r.put("page", page);
        return r;
    }

    String downloadUrl(long modId, long fileId) throws Exception {
        return get("/v1/mods/" + modId + "/files/" + fileId + "/download-url").getString("data");
    }

    void download(String url, File out, Progress pr) throws Exception {
        HttpURLConnection c = open(url);
        try {
            c.setInstanceFollowRedirects(true);
            int code = c.getResponseCode();
            if (code != 200) throw new HttpError(code, errorBody(c));
            long total = c.getContentLengthLong();
            try (InputStream in = c.getInputStream(); OutputStream os = new FileOutputStream(out)) {
                byte[] b = new byte[65536];
                int n, last = -1;
                long done = 0;
                while ((n = in.read(b)) > 0) {
                    os.write(b, 0, n);
                    done += n;
                    if (total > 0) {
                        int pct = (int) (done * 100 / total);
                        if (pct != last) {
                            last = pct;
                            pr.on(pct);
                        }
                    }
                }
            }
        } catch (Exception e) {
            out.delete();
            throw e;
        } finally {
            c.disconnect();
        }
    }
}
