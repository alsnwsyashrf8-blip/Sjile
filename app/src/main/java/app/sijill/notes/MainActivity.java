package app.sijill.notes;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.webkit.JavascriptInterface;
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

public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private WebView wv;
    private ValueCallback<Uri[]> fileCb;
    private byte[] pendingSave;

    public class Bridge {
        @JavascriptInterface
        public void save(String name, String mime, String base64) {
            final byte[] data = Base64.decode(base64, Base64.DEFAULT);
            runOnUiThread(() -> {
                pendingSave = data;
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(mime)
                        .putExtra(Intent.EXTRA_TITLE, name);
                try {
                    startActivityForResult(i, 2);
                } catch (Exception e) {
                    pendingSave = null;
                    Toast.makeText(MainActivity.this, "تعذر حفظ الملف", Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface
        public void print() {
            runOnUiThread(() -> {
                PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
                PrintDocumentAdapter a = wv.createPrintDocumentAdapter("Sijill");
                pm.print("Sijill", a, new PrintAttributes.Builder().build());
            });
        }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        wv = new WebView(this);
        wv.setBackgroundColor(Color.BLACK);
        setContentView(wv);

        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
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
            public void onPageFinished(WebView v, String u) {
                v.evaluateJavascript("window.print=function(){AndroidBridge.print()}", null);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (HOST.equals(u.getHost())) return false;
                startActivity(new Intent(Intent.ACTION_VIEW, u));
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
                    startActivityForResult(i, 1);
                } catch (Exception e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });

        wv.addJavascriptInterface(new Bridge(), "AndroidBridge");
        wv.loadUrl("https://" + HOST + "/assets/index.html");
    }

    @Override
    protected void onActivityResult(int rc, int res, Intent d) {
        if (rc == 1 && fileCb != null) {
            Uri[] uris = WebChromeClient.FileChooserParams.parseResult(res, d);
            if (res == RESULT_OK && d != null && d.getClipData() != null) {
                ClipData c = d.getClipData();
                uris = new Uri[c.getItemCount()];
                for (int i = 0; i < uris.length; i++) uris[i] = c.getItemAt(i).getUri();
            }
            fileCb.onReceiveValue(uris);
            fileCb = null;
        } else if (rc == 2) {
            if (res == RESULT_OK && d != null && d.getData() != null && pendingSave != null) {
                try (OutputStream o = getContentResolver().openOutputStream(d.getData())) {
                    o.write(pendingSave);
                    Toast.makeText(this, "تم حفظ الملف", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(this, "تعذر حفظ الملف", Toast.LENGTH_LONG).show();
                }
            }
            pendingSave = null;
        } else {
            super.onActivityResult(rc, res, d);
        }
    }

    @Override
    public void onBackPressed() {
        wv.evaluateJavascript(
                "(function(){var r=document.getElementById('reader');return !!((r&&r.classList.contains('on'))||document.querySelector('.bk'))})()",
                v -> {
                    if ("true".equals(v)) {
                        wv.evaluateJavascript("document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',bubbles:true}))", null);
                    } else {
                        finish();
                    }
                });
    }
}
