package app.modsopener;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.provider.OpenableColumns;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.core.content.FileProvider;
import androidx.webkit.WebViewAssetLoader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private static final String MINECRAFT = "com.mojang.minecraftpe";
    private static final String AUTH = "app.modsopener.files";
    private static final int RC_PICK = 1;
    private WebView wv;
    private final ExecutorService pool = Executors.newFixedThreadPool(3);

    private SharedPreferences prefs() {
        return getSharedPreferences("modvault", MODE_PRIVATE);
    }

    private void reply(String fn, String id, String json) {
        final String code = "window." + fn + "&&window." + fn + "(" + JSONObject.quote(id) + "," + json + ")";
        runOnUiThread(() -> js(code));
    }

    private String failure(Exception e) {
        String err = "net";
        int code = 0;
        String detail = "";
        if (e instanceof CurseForge.HttpError) {
            CurseForge.HttpError h = (CurseForge.HttpError) e;
            code = h.code;
            detail = h.body;
            err = (code == 401 || code == 403) ? "auth" : (code == 429 ? "limit" : "http");
        } else if (e.getMessage() != null) {
            detail = e.getMessage();
        }
        try {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("err", err);
            o.put("code", code);
            o.put("detail", detail.length() > 160 ? detail.substring(0, 160) : detail);
            return o.toString();
        } catch (Exception x) {
            return "{\"ok\":false,\"err\":\"net\"}";
        }
    }

    public class Bridge {
        @JavascriptInterface
        public String list() {
            JSONArray arr = new JSONArray();
            final List<File> missing = new ArrayList<>();
            try {
                File[] files = dir().listFiles();
                if (files != null) {
                    Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
                    for (File f : files) {
                        JSONObject o = new JSONObject();
                        File sf = meta(f, "sum");
                        if (sf.exists()) {
                            try {
                                o = new JSONObject(new String(Files.readAllBytes(sf.toPath()), StandardCharsets.UTF_8));
                            } catch (Exception ignored) {
                            }
                        } else {
                            missing.add(f);
                        }
                        o.put("name", f.getName());
                        o.put("size", f.length());
                        o.put("time", f.lastModified());
                        arr.put(o);
                    }
                }
            } catch (Exception ignored) {
            }
            if (!missing.isEmpty()) {
                new Thread(() -> {
                    for (File f : missing) analyze(f);
                    runOnUiThread(() -> js("window.__added&&window.__added(0)"));
                }).start();
            }
            return arr.toString();
        }

        @JavascriptInterface
        public String detail(String name) {
            File f = new File(dir(), new File(name).getName());
            File ff = meta(f, "full");
            if (!ff.exists()) analyze(f);
            try {
                return new String(Files.readAllBytes(ff.toPath()), StandardCharsets.UTF_8);
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public String install(String name) {
            File f = new File(dir(), new File(name).getName());
            if (!f.exists()) return "missing";
            if (!getPackageManager().canRequestPackageInstalls()) {
                runOnUiThread(() -> startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName()))));
                return "need_permission";
            }
            try {
                Uri uri = FileProvider.getUriForFile(MainActivity.this, AUTH, f);
                Intent i = new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiThread(() -> startActivity(i));
                return "ok";
            } catch (Exception e) {
                return "error";
            }
        }

        @JavascriptInterface
        public void pick() {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*")
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try {
                    startActivityForResult(i, RC_PICK);
                } catch (Exception e) {
                    js("window.__added&&window.__added(0)");
                }
            });
        }

        @JavascriptInterface
        public boolean cfHasKey() {
            return !prefs().getString("cf_key", "").isEmpty();
        }

        @JavascriptInterface
        public void cfSetKey(String key) {
            prefs().edit().putString("cf_key", key == null ? "" : key.replaceAll("[^\\x21-\\x7E]", "")).remove("cf_game").apply();
        }

        @JavascriptInterface
        public void openUrl(String url) {
            if (url == null || !url.startsWith("https://")) return;
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception ignored) {
                }
            });
        }

        @JavascriptInterface
        public void cfClasses(final String id) {
            pool.execute(() -> {
                try {
                    CurseForge cf = new CurseForge(prefs().getString("cf_key", ""), prefs());
                    JSONObject r = new JSONObject();
                    r.put("ok", true);
                    r.put("data", cf.classes());
                    reply("__cf", id, r.toString());
                } catch (Exception e) {
                    reply("__cf", id, failure(e));
                }
            });
        }

        @JavascriptInterface
        public void cfSearch(final String id, final String q, final int classId, final int page) {
            pool.execute(() -> {
                try {
                    CurseForge cf = new CurseForge(prefs().getString("cf_key", ""), prefs());
                    JSONObject r = cf.search(q, classId, page);
                    r.put("ok", true);
                    reply("__cf", id, r.toString());
                } catch (Exception e) {
                    reply("__cf", id, failure(e));
                }
            });
        }

        @JavascriptInterface
        public void cfDownload(final String id, final long modId, final long fileId, final String url, final String fileName) {
            pool.execute(() -> {
                try {
                    CurseForge cf = new CurseForge(prefs().getString("cf_key", ""), prefs());
                    String u = url;
                    if (u == null || u.isEmpty()) u = cf.downloadUrl(modId, fileId);
                    File out = unique(new File(dir(), fixName(fileName == null || fileName.isEmpty() ? "mod.mcaddon" : fileName)));
                    cf.download(u, out, pct -> reply("__cfp", id, String.valueOf(pct)));
                    analyze(out);
                    reply("__cfd", id, "{\"ok\":true}");
                    runOnUiThread(() -> js("window.__added&&window.__added(1)"));
                } catch (Exception e) {
                    String err = "net";
                    if (e instanceof CurseForge.HttpError) {
                        int c = ((CurseForge.HttpError) e).code;
                        err = c == 403 ? "blocked" : (c == 401 ? "auth" : "http");
                    }
                    reply("__cfd", id, "{\"ok\":false,\"err\":\"" + err + "\"}");
                }
            });
        }

        @JavascriptInterface
        public boolean installed() {
            return getPackageManager().getLaunchIntentForPackage(MINECRAFT) != null;
        }

        @JavascriptInterface
        public String launch() {
            Intent i = getPackageManager().getLaunchIntentForPackage(MINECRAFT);
            if (i == null) return "no_minecraft";
            final Intent fi = i;
            runOnUiThread(() -> startActivity(fi));
            return "ok";
        }

        @JavascriptInterface
        public String open(String name) {
            if (getPackageManager().getLaunchIntentForPackage(MINECRAFT) == null) return "no_minecraft";
            File f = new File(dir(), new File(name).getName());
            if (!f.exists()) return "missing";
            try {
                Uri uri = FileProvider.getUriForFile(MainActivity.this, AUTH, f);
                Intent i = new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "*/*")
                        .setPackage(MINECRAFT)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiThread(() -> {
                    try {
                        startActivity(i);
                    } catch (Exception e) {
                        js("window.__openFailed&&window.__openFailed()");
                    }
                });
                return "ok";
            } catch (Exception e) {
                return "error";
            }
        }

        @JavascriptInterface
        public boolean remove(String name) {
            File f = new File(dir(), new File(name).getName());
            meta(f, "sum").delete();
            meta(f, "full").delete();
            return f.delete();
        }
    }

    private File dir() {
        File d = new File(getFilesDir(), "mods");
        d.mkdirs();
        return d;
    }

    private void js(String code) {
        wv.evaluateJavascript(code, null);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.parseColor("#0A0F0C"));
        getWindow().setNavigationBarColor(Color.parseColor("#0A0F0C"));
        wv = new WebView(this);
        wv.setBackgroundColor(Color.parseColor("#0A0F0C"));
        setContentView(wv);

        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return loader.shouldInterceptRequest(r.getUrl());
            }
        });
        wv.addJavascriptInterface(new Bridge(), "AndroidBridge");
        wv.loadUrl("https://" + HOST + "/assets/index.html");
    }

    @Override
    protected void onActivityResult(int rc, int res, Intent d) {
        if (rc != RC_PICK) {
            super.onActivityResult(rc, res, d);
            return;
        }
        final List<Uri> uris = new ArrayList<>();
        if (res == RESULT_OK && d != null) {
            if (d.getClipData() != null) {
                ClipData c = d.getClipData();
                for (int i = 0; i < c.getItemCount(); i++) uris.add(c.getItemAt(i).getUri());
            } else if (d.getData() != null) {
                uris.add(d.getData());
            }
        }
        if (uris.isEmpty()) {
            js("window.__added&&window.__added(0)");
            return;
        }
        js("window.__busy&&window.__busy(true)");
        new Thread(() -> {
            int added = 0;
            for (Uri u : uris) {
                File f = copy(u);
                if (f != null) {
                    analyze(f);
                    added++;
                }
            }
            final int n = added;
            runOnUiThread(() -> {
                js("window.__busy&&window.__busy(false)");
                js("window.__added&&window.__added(" + n + ")");
            });
        }).start();
    }

    private File meta(File f, String kind) {
        File d = new File(getFilesDir(), "meta");
        d.mkdirs();
        return new File(d, f.getName() + "." + kind + ".json");
    }

    private void analyze(File f) {
        JSONObject[] r = new ModReader(this).read(f);
        try {
            Files.write(meta(f, "sum").toPath(), r[0].toString().getBytes(StandardCharsets.UTF_8));
            Files.write(meta(f, "full").toPath(), r[1].toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private File copy(Uri src) {
        try {
            String name = fixName(displayName(src));
            File out = unique(new File(dir(), name));
            try (InputStream in = getContentResolver().openInputStream(src);
                 OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    private String displayName(Uri uri) {
        String name = null;
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
            }
        } catch (Exception ignored) {
        }
        return name == null ? "mod.mcaddon" : name;
    }

    private String fixName(String n) {
        n = n.replaceAll("[\\\\/:*?\"<>|]", "_");
        String l = n.toLowerCase(Locale.ROOT);
        if (l.endsWith(".mcaddon") || l.endsWith(".mcpack") || l.endsWith(".mcworld") || l.endsWith(".mctemplate") || l.endsWith(".apk"))
            return n;
        int dot = n.lastIndexOf('.');
        return (dot > 0 ? n.substring(0, dot) : n) + ".mcaddon";
    }

    private File unique(File f) {
        if (!f.exists()) return f;
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        String base = n.substring(0, dot), ext = n.substring(dot);
        for (int i = 2; ; i++) {
            File c = new File(f.getParentFile(), base + "-" + i + ext);
            if (!c.exists()) return c;
        }
    }

    @Override
    public void onBackPressed() {
        wv.evaluateJavascript("(function(){return window.__back?window.__back():false})()", v -> {
            if (!"true".equals(v)) finish();
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        wv.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        wv.onResume();
        js("window.__refresh&&window.__refresh()");
    }
}
