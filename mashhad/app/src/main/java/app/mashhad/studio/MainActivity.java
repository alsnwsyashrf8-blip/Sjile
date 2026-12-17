package app.mashhad.studio;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.webkit.WebViewAssetLoader;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private static final int RC_FILE = 1, RC_SAVE = 2, RC_PERM = 3;
    private WebView wv;
    private ValueCallback<Uri[]> fileCb;
    private PermissionRequest pendingPerm;
    private OutputStream saveOut;
    private String saveName, saveMime;

    public class Bridge {
        /** Step 1: JS asks for a place to save; step 2: the picker result calls window.__saveReady(true/false). */
        @JavascriptInterface
        public void openSave(String name, String mime) {
            runOnUiThread(() -> {
                closeQuietly();
                saveName = name;
                saveMime = mime;
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(mime)
                        .putExtra(Intent.EXTRA_TITLE, name);
                try {
                    startActivityForResult(i, RC_SAVE);
                } catch (Exception e) {
                    js("window.__saveReady&&window.__saveReady(false)");
                }
            });
        }

        @JavascriptInterface
        public synchronized void write(String base64) {
            try {
                if (saveOut != null) saveOut.write(Base64.decode(base64, Base64.DEFAULT));
            } catch (Exception e) {
                closeQuietly();
            }
        }

        @JavascriptInterface
        public synchronized void close(boolean ok) {
            closeQuietly();
            runOnUiThread(() -> Toast.makeText(MainActivity.this,
                    ok ? "تم حفظ الملف" : "تعذر حفظ الملف", Toast.LENGTH_SHORT).show());
        }
    }

    private synchronized void closeQuietly() {
        try {
            if (saveOut != null) saveOut.close();
        } catch (Exception ignored) {
        }
        saveOut = null;
    }

    private void js(String code) {
        wv.evaluateJavascript(code, null);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.parseColor("#050B0D"));
        getWindow().setNavigationBarColor(Color.parseColor("#050B0D"));
        wv = new WebView(this);
        wv.setBackgroundColor(Color.parseColor("#050B0D"));
        setContentView(wv);

        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return loader.shouldInterceptRequest(r.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (HOST.equals(u.getHost())) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (Exception ignored) {
                }
                return true;
            }
        });

        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try {
                    Intent i = p.createIntent();
                    if (p.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    }
                    startActivityForResult(i, RC_FILE);
                } catch (Exception e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }

            @Override
            public void onPermissionRequest(final PermissionRequest req) {
                runOnUiThread(() -> askPermissions(req));
            }
        });

        wv.addJavascriptInterface(new Bridge(), "AndroidBridge");
        wv.loadUrl("https://" + HOST + "/assets/index.html");
    }

    /** Maps the web permission (camera / microphone) to Android runtime permissions, then grants. */
    private void askPermissions(PermissionRequest req) {
        List<String> need = new ArrayList<>();
        for (String r : req.getResources()) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)
                    && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                need.add(Manifest.permission.CAMERA);
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)
                    && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                need.add(Manifest.permission.RECORD_AUDIO);
        }
        if (need.isEmpty()) {
            req.grant(req.getResources());
        } else {
            if (pendingPerm != null) pendingPerm.deny();
            pendingPerm = req;
            requestPermissions(need.toArray(new String[0]), RC_PERM);
        }
    }

    @Override
    public void onRequestPermissionsResult(int rc, String[] perms, int[] results) {
        if (rc != RC_PERM || pendingPerm == null) return;
        PermissionRequest req = pendingPerm;
        pendingPerm = null;
        List<String> ok = new ArrayList<>();
        for (String r : req.getResources()) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)
                    && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) ok.add(r);
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)
                    && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) ok.add(r);
        }
        if (ok.isEmpty()) req.deny();
        else req.grant(ok.toArray(new String[0]));
    }

    @Override
    protected void onActivityResult(int rc, int res, Intent d) {
        if (rc == RC_FILE && fileCb != null) {
            Uri[] uris = WebChromeClient.FileChooserParams.parseResult(res, d);
            if (res == RESULT_OK && d != null && d.getClipData() != null) {
                ClipData c = d.getClipData();
                uris = new Uri[c.getItemCount()];
                for (int i = 0; i < uris.length; i++) uris[i] = c.getItemAt(i).getUri();
            }
            fileCb.onReceiveValue(uris);
            fileCb = null;
        } else if (rc == RC_SAVE) {
            boolean ok = false;
            if (res == RESULT_OK && d != null && d.getData() != null) {
                try {
                    saveOut = getContentResolver().openOutputStream(d.getData());
                    ok = saveOut != null;
                } catch (Exception e) {
                    saveOut = null;
                }
            }
            js("window.__saveReady&&window.__saveReady(" + ok + ")");
        } else {
            super.onActivityResult(rc, res, d);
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
    }
}
