package com.fotoayna.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Ekran koruyucu görünümü: fotoğraflar yavaşça yakınlaşarak yumuşak geçişle değişir, köşede saat. */
public class SaverView extends FrameLayout {
    private final Store store;
    private final SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final FrameLayout[] slides = new FrameLayout[2];
    private final TextView clock, date, empty;
    private final List<String> order = new ArrayList<>();
    private int pos = 0, front = 0;
    private boolean running = false;
    private final int maxSide;

    public SaverView(Context c) {
        super(c);
        store = Store.get(c);
        prefs = c.getSharedPreferences("fotoayna", Context.MODE_PRIVATE);
        setBackgroundColor(Color.BLACK);
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        maxSide = Math.max(1920, Math.max(dm.widthPixels, dm.heightPixels));

        for (int i = 0; i < 2; i++) {
            FrameLayout s = new FrameLayout(c);
            ImageView blur = new ImageView(c);
            blur.setScaleType(ImageView.ScaleType.CENTER_CROP);
            blur.setAlpha(0.45f);
            ImageView img = new ImageView(c);
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            s.addView(blur, new LayoutParams(-1, -1));
            s.addView(img, new LayoutParams(-1, -1));
            s.setAlpha(0f);
            slides[i] = s;
            addView(s, new LayoutParams(-1, -1));
        }

        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.END);
        clock = text(c, 64);
        date = text(c, 22);
        box.addView(clock);
        box.addView(date);
        LayoutParams lp = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        int m = (int) (48 * dm.density);
        lp.setMargins(m, m, m, m);
        addView(box, lp);

        empty = text(c, 26);
        empty.setText("FotoAyna'da henüz fotoğraf yok");
        empty.setVisibility(GONE);
        addView(empty, new LayoutParams(-2, -2, Gravity.CENTER));
    }

    private static TextView text(Context c, int sp) {
        TextView t = new TextView(c);
        t.setTextColor(Color.WHITE);
        t.setTextSize(sp);
        t.setShadowLayer(12, 0, 2, 0xCC000000);
        return t;
    }

    public void start() {
        if (running) return;
        running = true;
        clock.setVisibility(prefs.getBoolean("saverClock", true) ? VISIBLE : GONE);
        date.setVisibility(clock.getVisibility());
        tickClock();
        next();
    }

    public void stop() {
        running = false;
        ui.removeCallbacksAndMessages(null);
    }

    private void tickClock() {
        if (!running) return;
        Date now = new Date();
        Locale tr = new Locale("tr", "TR");
        clock.setText(new SimpleDateFormat("HH:mm", tr).format(now));
        date.setText(new SimpleDateFormat("d MMMM EEEE", tr).format(now));
        ui.postDelayed(this::tickClock, 15000);
    }

    private void refill() {
        String album = prefs.getString("saverAlbum", "*");
        List<String> list = store.photoList("*".equals(album) ? null : album);
        if (list.isEmpty() && !"*".equals(album)) list = store.photoList(null);
        Collections.shuffle(list);
        order.clear();
        order.addAll(list);
        pos = 0;
    }

    private void next() {
        if (!running) return;
        if (pos >= order.size()) refill();
        if (order.isEmpty()) {
            empty.setVisibility(VISIBLE);
            ui.postDelayed(this::next, 30000);
            return;
        }
        empty.setVisibility(GONE);
        final String rel = order.get(pos++);
        final File f = store.viewFile(rel);
        bg.execute(() -> {
            Bitmap big = decode(f, maxSide);
            Bitmap small = big == null ? null : Bitmap.createScaledBitmap(big, 24, Math.max(1, 24 * big.getHeight() / Math.max(1, big.getWidth())), true);
            ui.post(() -> show(big, small));
        });
    }

    private void show(Bitmap big, Bitmap small) {
        if (!running) return;
        int sec = Math.max(5, prefs.getInt("saverSec", 15));
        if (big == null) { ui.postDelayed(this::next, 500); return; }
        int back = front;
        front = 1 - front;
        FrameLayout s = slides[front];
        ((ImageView) s.getChildAt(0)).setImageBitmap(small);
        ((ImageView) s.getChildAt(1)).setImageBitmap(big);
        s.bringToFront();
        bringClockToFront();
        s.setScaleX(1f);
        s.setScaleY(1f);
        s.setAlpha(0f);
        s.animate().alpha(1f).setDuration(1500).start();
        s.animate().scaleX(1.08f).scaleY(1.08f).setDuration(sec * 1000L + 1500).start();
        FrameLayout old = slides[back];
        ui.postDelayed(() -> {
            old.setAlpha(0f);
            ((ImageView) old.getChildAt(1)).setImageDrawable(null);
            ((ImageView) old.getChildAt(0)).setImageDrawable(null);
        }, 1600);
        ui.postDelayed(this::next, sec * 1000L);
    }

    private void bringClockToFront() {
        for (int i = 0; i < getChildCount(); i++) {
            if (getChildAt(i) instanceof LinearLayout) { getChildAt(i).bringToFront(); break; }
        }
        empty.bringToFront();
    }

    private static Bitmap decode(File f, int max) {
        if (!f.exists()) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= max) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Throwable e) {
            return null;
        }
    }
}
