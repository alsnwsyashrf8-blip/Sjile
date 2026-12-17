package app.modsopener;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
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
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private static final String MINECRAFT = "com.mojang.minecraftpe";
    private static final String AUTH = "app.modsopener.files";
    private static final int RC_PICK = 1;
    private WebView wv;

    public class Bridge {
        @JavascriptInterface
        public String list() {
            JSONArray arr = new JSONArray();
            try {
                File[] files = dir().listFiles();
                if (files != null) {
                    Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
                    for (File f : files) {
                        JSONObject o = new JSONObject();
                        o.put("name", f.getName());
                        o.put("size", f.length());
                        o.put("time", f.lastModified());
                        arr.put(o);
                    }
                }
            } catch (Exception ignored) {
            }
            return arr.toString();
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
            return new File(dir(), new File(name).getName()).delete();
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
        int added = 0;
        if (res == RESULT_OK && d != null) {
            if (d.getClipData() != null) {
                ClipData c = d.getClipData();
                for (int i = 0; i < c.getItemCount(); i++) {
                    if (copy(c.getItemAt(i).getUri())) added++;
                }
            } else if (d.getData() != null && copy(d.getData())) {
                added++;
            }
        }
        js("window.__added&&window.__added(" + added + ")");
    }

    private boolean copy(Uri src) {
        try {
            String name = fixName(displayName(src));
            File out = unique(new File(dir(), name));
            try (InputStream in = getContentResolver().openInputStream(src);
                 OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            }
            return true;
        } catch (Exception e) {
            return false;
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
        if (l.endsWith(".mcaddon") || l.endsWith(".mcpack") || l.endsWith(".mcworld") || l.endsWith(".mctemplate"))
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
        finish();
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
