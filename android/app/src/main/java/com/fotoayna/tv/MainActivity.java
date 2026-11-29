package com.fotoayna.tv;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

/**
 * Arayüz her zaman projektördeki yerel kopyadan açılır (PC kapalıyken de çalışır).
 * PC açıksa Sync arka planda iki yönlü eşitler.
 */
public class MainActivity extends Activity {
    private static final String LOCAL = "http://127.0.0.1:" + LocalServer.PORT + "/";

    private WebView web;
    private View setup;
    private TextView status;
    private EditText ipInput;
    private Sync sync;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);

        LocalServer.start(this);
        sync = Sync.get(this);
        sync.startLoop();
        SyncJob.schedule(this);

        web = findViewById(R.id.web);
        setup = findViewById(R.id.setup);
        status = findViewById(R.id.status);
        ipInput = findViewById(R.id.ip);
        Button btnFind = findViewById(R.id.btnFind);
        Button btnConnect = findViewById(R.id.btnConnect);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.setBackgroundColor(0xFF0E0F12);
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                // Yerel sunucu henüz açılmadıysa kısa süre sonra yeniden dene
                if (req.isForMainFrame()) web.postDelayed(() -> web.loadUrl(LOCAL), 700);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                web.requestFocus();
            }
        });

        btnFind.setOnClickListener(v -> findPc());
        btnConnect.setOnClickListener(v -> connectManual());
        ipInput.setOnEditorActionListener((v, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_DONE || id == EditorInfo.IME_ACTION_GO) {
                connectManual();
                return true;
            }
            return false;
        });

        showWeb();
    }

    private void showWeb() {
        setup.setVisibility(View.GONE);
        web.setVisibility(View.VISIBLE);
        if (web.getUrl() == null) web.postDelayed(() -> web.loadUrl(LOCAL), 200);
        web.requestFocus();
    }

    private void showSetup(String msg) {
        web.setVisibility(View.GONE);
        setup.setVisibility(View.VISIBLE);
        status.setText(msg);
        String url = sync.url();
        if (ipInput.getText().length() == 0 && url != null) {
            ipInput.setText(url.replace("http://", "").replace(":8765/", "").replace("/", ""));
        }
        findViewById(R.id.btnFind).requestFocus();
    }

    private void findPc() {
        status.setText("PC aranıyor…");
        new Thread(() -> {
            String found = sync.discover();
            runOnUiThread(() -> {
                if (found != null) {
                    sync.setUrl(found);
                    showWeb();
                } else {
                    status.setText("PC bulunamadı. PC'de FotoAyna açık mı? Açıksa penceresinde yazan adresi gir.");
                    ipInput.requestFocus();
                }
            });
        }).start();
    }

    private void connectManual() {
        String in = ipInput.getText().toString().trim().replace("http://", "");
        while (in.endsWith("/")) in = in.substring(0, in.length() - 1);
        if (in.isEmpty()) {
            status.setText("PC'deki FotoAyna penceresinde yazan adresi gir (örn. 192.168.1.20).");
            return;
        }
        if (!in.contains(":")) in = in + ":8765";
        sync.setUrl("http://" + in + "/");
        showWeb();
    }

    @Override
    public void onBackPressed() {
        if (setup.getVisibility() == View.VISIBLE) {
            showWeb();
            return;
        }
        web.evaluateJavascript("(window.fotoBack && window.fotoBack()) ? '1' : '0'", v -> {
            if (v == null || !v.contains("1")) finish();
        });
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_MENU && e.getAction() == KeyEvent.ACTION_UP
                && web.getVisibility() == View.VISIBLE) {
            web.evaluateJavascript("document.getElementById('btnSettings').click()", null);
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        sync.wake();
    }

    @Override
    protected void onPause() {
        web.onPause();
        super.onPause();
    }

    private class Bridge {
        @JavascriptInterface
        public void keepScreenOn(boolean on) {
            runOnUiThread(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        @JavascriptInterface
        public void changeServer() {
            runOnUiThread(() -> showSetup("PC'yi otomatik bul veya adresini gir."));
        }
    }
}
