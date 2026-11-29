package com.fotoayna.tv;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;

/** Ekran koruyucuyu uygulama içinden önizler; herhangi bir tuş kapatır. */
public class SaverPreview extends Activity {
    private SaverView view;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view = new SaverView(this);
        setContentView(view);
        view.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override
    protected void onResume() { super.onResume(); view.start(); }

    @Override
    protected void onPause() { view.stop(); super.onPause(); }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) { finish(); return true; }
}
