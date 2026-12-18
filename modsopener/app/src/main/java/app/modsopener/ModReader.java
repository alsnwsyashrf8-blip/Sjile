package app.modsopener;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Reads a Minecraft Bedrock mod (zip based) or an APK and describes it as JSON. */
class ModReader {
    private static final int MAX_ENTRY = 4 * 1024 * 1024;
    private static final int MAX_IMAGE_BYTES = 16 * 1024 * 1024;
    private static final int MAX_IMAGES = 6;

    private final Context ctx;

    ModReader(Context c) {
        ctx = c;
    }

    private static class Img {
        String path;
        byte[] data;
        long score;
    }

    private static class Scan {
        Map<String, byte[]> small = new HashMap<>();
        List<Img> images = new ArrayList<>();
        long imageBytes = 0;
        int entries = 0;
    }

    /** Returns {summary, full}. */
    JSONObject[] read(File f) {
        JSONObject full = new JSONObject();
        JSONObject sum = new JSONObject();
        try {
            String lower = f.getName().toLowerCase(Locale.ROOT);
            full.put("file", f.getName());
            full.put("size", f.length());
            if (lower.endsWith(".apk")) {
                readApk(f, full);
            } else {
                readZip(f, full);
            }
            sum.put("kind", full.optString("kind", "unknown"));
            sum.put("images", full.optJSONArray("images") == null ? 0 : full.getJSONArray("images").length());
            if ("apk".equals(full.optString("kind"))) {
                JSONObject a = full.getJSONObject("apk");
                sum.put("title", a.optString("label"));
                sum.put("sub", a.optString("version"));
                sum.put("icon", a.optString("icon"));
                sum.put("type", "apk");
            } else {
                JSONArray packs = full.optJSONArray("packs");
                if (packs != null && packs.length() > 0) {
                    JSONObject p = packs.getJSONObject(0);
                    sum.put("title", p.optString("name"));
                    sum.put("sub", p.optString("version"));
                    sum.put("icon", p.optString("icon"));
                    sum.put("type", p.optString("type"));
                    sum.put("packs", packs.length());
                }
            }
        } catch (Throwable e) {
            // keep whatever was collected
        }
        return new JSONObject[]{sum, full};
    }

    // ---------------------------------------------------------------- zip

    private void readZip(File f, JSONObject full) throws Exception {
        Scan sc = new Scan();
        try (InputStream in = new FileInputStream(f)) {
            scan(in, "", 0, sc);
        }
        // group manifests by folder
        List<String> manifests = new ArrayList<>();
        for (String k : sc.small.keySet()) if (k.endsWith("manifest.json")) manifests.add(k);
        Collections.sort(manifests);
        JSONArray packs = new JSONArray();
        java.util.Set<String> iconPaths = new java.util.HashSet<>();
        for (String mk : manifests) {
            String dir = mk.substring(0, mk.length() - "manifest.json".length());
            JSONObject m;
            try {
                m = new JSONObject(clean(new String(sc.small.get(mk), StandardCharsets.UTF_8)));
            } catch (Exception e) {
                continue;
            }
            JSONObject h = m.optJSONObject("header");
            if (h == null) continue;
            Map<String, String> lang = lang(sc, dir);
            JSONObject p = new JSONObject();
            p.put("name", resolve(h.optString("name"), lang));
            p.put("description", resolve(h.optString("description"), lang));
            p.put("version", ver(h.opt("version")));
            p.put("uuid", h.optString("uuid"));
            p.put("minEngine", ver(h.opt("min_engine_version")));
            JSONArray mods = m.optJSONArray("modules");
            String type = "";
            if (mods != null && mods.length() > 0) type = mods.getJSONObject(0).optString("type");
            p.put("type", type);
            JSONObject meta = m.optJSONObject("metadata");
            if (meta != null) {
                JSONArray au = meta.optJSONArray("authors");
                if (au != null && au.length() > 0) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < au.length(); i++) sb.append(i > 0 ? "، " : "").append(au.optString(i));
                    p.put("authors", sb.toString());
                }
                if (meta.has("url")) p.put("url", meta.optString("url"));
                if (meta.has("license")) p.put("license", meta.optString("license"));
            }
            String ik = null;
            for (String k : sc.small.keySet()) {
                if (k.equals(dir + "pack_icon.png") || k.equals(dir + "pack_icon.jpg") || k.equals(dir + "pack_icon.jpeg")) ik = k;
            }
            if (ik != null) {
                iconPaths.add(ik);
                String uri = dataUri(sc.small.get(ik), 160, true);
                if (uri != null) p.put("icon", uri);
            }
            packs.put(p);
        }
        // worlds
        if (packs.length() == 0) {
            for (String k : sc.small.keySet()) {
                if (k.endsWith("levelname.txt")) {
                    String dir = k.substring(0, k.length() - "levelname.txt".length());
                    JSONObject p = new JSONObject();
                    p.put("name", new String(sc.small.get(k), StandardCharsets.UTF_8).trim());
                    p.put("description", "");
                    p.put("version", "");
                    p.put("type", "world");
                    for (String ik : sc.small.keySet()) {
                        if (ik.startsWith(dir) && ik.contains("world_icon")) {
                            iconPaths.add(ik);
                            String uri = dataUri(sc.small.get(ik), 160, false);
                            if (uri != null) p.put("icon", uri);
                        }
                    }
                    packs.put(p);
                    break;
                }
            }
        }
        full.put("packs", packs);
        full.put("kind", packs.length() > 0 ? "bedrock" : "unknown");

        // gallery
        for (Img i : sc.images) {
            if (iconPaths.contains(i.path)) {
                i.score = -1;
            }
        }
        Collections.sort(sc.images, (a, b) -> Long.compare(b.score, a.score));
        JSONArray imgs = new JSONArray();
        for (Img i : sc.images) {
            if (imgs.length() >= MAX_IMAGES) break;
            if (i.score < 0) continue;
            int[] d = dims(i.data);
            if (d == null || d[0] < 32 || d[1] < 32) continue;
            String uri = dataUri(i.data, 720, false);
            if (uri == null) continue;
            JSONObject o = new JSONObject();
            o.put("src", uri);
            o.put("w", d[0]);
            o.put("h", d[1]);
            imgs.put(o);
        }
        full.put("images", imgs);
        full.put("entries", sc.entries);
    }

    private void scan(InputStream raw, String prefix, int depth, Scan sc) throws Exception {
        ZipInputStream zis = new ZipInputStream(raw);
        ZipEntry e;
        while ((e = zis.getNextEntry()) != null) {
            if (e.isDirectory()) continue;
            if (++sc.entries > 20000) break;
            String name = e.getName().replace('\\', '/');
            String l = name.toLowerCase(Locale.ROOT);
            String key = (prefix + l);
            boolean nested = l.endsWith(".mcpack") || l.endsWith(".mcaddon") || l.endsWith(".zip")
                    || l.endsWith(".mcworld") || l.endsWith(".mctemplate");
            if (nested && depth < 2) {
                InputStream guard = new FilterInputStream(zis) {
                    @Override
                    public void close() {
                    }
                };
                try {
                    scan(guard, key + "/", depth + 1, sc);
                } catch (Exception ignored) {
                }
                continue;
            }
            boolean isImg = l.endsWith(".png") || l.endsWith(".jpg") || l.endsWith(".jpeg");
            boolean wanted = l.endsWith("manifest.json") || l.endsWith("levelname.txt")
                    || l.endsWith("pack_icon.png") || l.endsWith("pack_icon.jpg") || l.endsWith("pack_icon.jpeg")
                    || l.contains("world_icon")
                    || (l.contains("/texts/") || l.startsWith("texts/") || l.contains("texts/")) && l.endsWith(".lang");
            if (!wanted && !isImg) continue;
            byte[] data = readLimited(zis, MAX_ENTRY);
            if (data == null) continue;
            if (wanted) sc.small.put(key, data);
            if (isImg && !l.contains("pack_icon") && !l.contains("world_icon")
                    && sc.imageBytes + data.length <= MAX_IMAGE_BYTES) {
                Img im = new Img();
                im.path = key;
                im.data = data;
                String base = l.substring(l.lastIndexOf('/') + 1);
                long bonus = 0;
                for (String kw : new String[]{"screenshot", "preview", "banner", "cover", "promo", "thumb", "poster", "logo", "icon"}) {
                    if (base.contains(kw)) bonus = 1_000_000_000L;
                }
                im.score = bonus + data.length;
                sc.images.add(im);
                sc.imageBytes += data.length;
            }
        }
    }

    private byte[] readLimited(InputStream in, int max) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n, total = 0;
        boolean over = false;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > max) {
                over = true;
                continue; // drain
            }
            out.write(buf, 0, n);
        }
        return over ? null : out.toByteArray();
    }

    private Map<String, String> lang(Scan sc, String dir) {
        Map<String, String> m = new HashMap<>();
        for (String code : new String[]{"en_us", "ar_sa"}) {
            byte[] b = sc.small.get(dir + "texts/" + code + ".lang");
            if (b == null) continue;
            for (String line : new String(b, StandardCharsets.UTF_8).split("\\r?\\n")) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String v = line.substring(eq + 1);
                int c = v.indexOf("\t#");
                if (c >= 0) v = v.substring(0, c);
                m.put(line.substring(0, eq).trim(), v.trim());
            }
        }
        return m;
    }

    private String resolve(String s, Map<String, String> lang) {
        if (s == null) return "";
        String v = lang.containsKey(s) ? lang.get(s) : s;
        return v.replaceAll("§.", "").trim();
    }

    private String ver(Object o) {
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length(); i++) sb.append(i > 0 ? "." : "").append(a.optString(i));
            return sb.toString();
        }
        return o == null ? "" : String.valueOf(o);
    }

    private String clean(String s) {
        if (s.startsWith("\uFEFF")) s = s.substring(1);
        // strip // line comments outside strings and /* */ blocks
        StringBuilder out = new StringBuilder();
        boolean str = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (str) {
                out.append(c);
                if (c == '\\' && i + 1 < s.length()) out.append(s.charAt(++i));
                else if (c == '"') str = false;
            } else if (c == '"') {
                str = true;
                out.append(c);
            } else if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
                while (i < s.length() && s.charAt(i) != '\n') i++;
            } else if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < s.length() && !(s.charAt(i) == '*' && s.charAt(i + 1) == '/')) i++;
                i++;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    // ---------------------------------------------------------------- apk

    private void readApk(File f, JSONObject full) throws Exception {
        full.put("kind", "apk");
        PackageManager pm = ctx.getPackageManager();
        PackageInfo pi = pm.getPackageArchiveInfo(f.getAbsolutePath(), 0);
        JSONObject a = new JSONObject();
        if (pi != null && pi.applicationInfo != null) {
            ApplicationInfo ai = pi.applicationInfo;
            ai.sourceDir = f.getAbsolutePath();
            ai.publicSourceDir = f.getAbsolutePath();
            CharSequence label = ai.loadLabel(pm);
            a.put("label", label == null ? f.getName() : label.toString());
            a.put("package", pi.packageName);
            a.put("version", pi.versionName == null ? "" : pi.versionName);
            a.put("versionCode", pi.versionCode);
            a.put("minSdk", ai.minSdkVersion);
            try {
                Drawable d = ai.loadIcon(pm);
                Bitmap b = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(b);
                d.setBounds(0, 0, 192, 192);
                d.draw(c);
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                b.compress(Bitmap.CompressFormat.PNG, 100, o);
                a.put("icon", "data:image/png;base64," + Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP));
            } catch (Throwable ignored) {
            }
        } else {
            a.put("label", f.getName());
            a.put("invalid", true);
        }
        full.put("apk", a);

        // images inside the apk
        Scan sc = new Scan();
        try (InputStream in = new FileInputStream(f)) {
            scanApkImages(in, sc);
        }
        Collections.sort(sc.images, (x, y) -> Long.compare(y.score, x.score));
        JSONArray imgs = new JSONArray();
        for (Img i : sc.images) {
            if (imgs.length() >= MAX_IMAGES) break;
            int[] d = dims(i.data);
            if (d == null || d[0] < 128 || d[1] < 128) continue;
            String uri = dataUri(i.data, 720, false);
            if (uri == null) continue;
            JSONObject o = new JSONObject();
            o.put("src", uri);
            o.put("w", d[0]);
            o.put("h", d[1]);
            imgs.put(o);
        }
        full.put("images", imgs);
    }

    private void scanApkImages(InputStream raw, Scan sc) throws Exception {
        ZipInputStream zis = new ZipInputStream(raw);
        ZipEntry e;
        while ((e = zis.getNextEntry()) != null) {
            if (e.isDirectory()) continue;
            String l = e.getName().toLowerCase(Locale.ROOT);
            if (!(l.endsWith(".png") || l.endsWith(".jpg") || l.endsWith(".jpeg"))) continue;
            if (!(l.startsWith("assets/") || l.startsWith("res/drawable"))) continue;
            byte[] data = readLimited(zis, MAX_ENTRY);
            if (data == null || sc.imageBytes + data.length > MAX_IMAGE_BYTES) continue;
            Img im = new Img();
            im.path = l;
            im.data = data;
            im.score = data.length;
            sc.images.add(im);
            sc.imageBytes += data.length;
        }
    }

    // ---------------------------------------------------------------- images

    private int[] dims(byte[] b) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(b, 0, b.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        return new int[]{o.outWidth, o.outHeight};
    }

    private String dataUri(byte[] b, int max, boolean png) {
        try {
            int[] d = dims(b);
            if (d == null) return null;
            int s = 1;
            while (d[0] / s > max * 2 || d[1] / s > max * 2) s *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = s;
            Bitmap bmp = BitmapFactory.decodeByteArray(b, 0, b.length, o);
            if (bmp == null) return null;
            int w = bmp.getWidth(), h = bmp.getHeight();
            if (Math.max(w, h) > max) {
                float k = (float) max / Math.max(w, h);
                bmp = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)), true);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bmp.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, png ? 100 : 82, out);
            return "data:image/" + (png ? "png" : "jpeg") + ";base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable t) {
            return null;
        }
    }
}
