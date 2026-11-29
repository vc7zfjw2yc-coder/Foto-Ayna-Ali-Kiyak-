package com.fotoayna.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.DhcpInfo;
import android.net.wifi.WifiManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * PC ile eşitleme. Sıra her zaman: 1) bekleyen değişiklikleri PC'ye gönder,
 * 2) PC'nin güncel halini çek ve eksik fotoğrafları indir.
 */
public class Sync {
    private static final int UDP_PORT = 8766;
    private static final int HTTP_PORT = 8765;
    private static final int VIEW_SIZE = 3840;           // projektör 4K
    private static final long MIN_FREE = 300L * 1024 * 1024;

    private static Sync instance;

    public static synchronized Sync get(Context c) {
        if (instance == null) instance = new Sync(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final Store store;
    private final SharedPreferences prefs;
    private final Object wakeLock = new Object();
    private final Object passLock = new Object();
    private boolean loopStarted = false;

    // durum (arayüzde gösterilir)
    private volatile boolean online = false;
    private volatile int dlDone = 0, dlTotal = 0;
    private volatile String error = null;
    private volatile long lastSync = 0, usedBytes = -1;
    private volatile String remoteVersion = null;
    private volatile boolean complete = false;
    private long lastDiscover = 0;

    private Sync(Context c) {
        ctx = c;
        store = Store.get(c);
        prefs = c.getSharedPreferences("fotoayna", Context.MODE_PRIVATE);
        lastSync = prefs.getLong("lastSync", 0);
    }

    String url() { return prefs.getString("url", null); }

    void setUrl(String u) {
        prefs.edit().putString("url", u).apply();
        remoteVersion = null;
        wake();
    }

    String pcLabel() {
        String u = url();
        return u == null ? "PC henüz bulunmadı" : u.replace("http://", "").replace("/", "");
    }

    JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            o.put("online", online).put("pending", store.pending()).put("dlDone", dlDone).put("dlTotal", dlTotal)
                    .put("error", error == null ? JSONObject.NULL : error).put("lastSync", lastSync)
                    .put("used", usedBytes).put("hasPc", url() != null);
        } catch (Exception ignored) {
        }
        return o;
    }

    void wake() {
        synchronized (wakeLock) { wakeLock.notifyAll(); }
    }

    /** Uygulama açıkken sürekli çalışan döngü. */
    synchronized void startLoop() {
        if (loopStarted) return;
        loopStarted = true;
        new Thread(() -> {
            while (true) {
                try {
                    runPass();
                } catch (Throwable ignored) {
                }
                synchronized (wakeLock) {
                    try { wakeLock.wait(online ? 3000 : 10000); } catch (InterruptedException ignored) { }
                }
            }
        }, "fotoayna-sync").start();
    }

    /** Tek eşitleme turu (arka plan görevi de bunu çağırır). */
    void runPass() {
        synchronized (passLock) {
            String base = url();
            if (base == null || !ping(base)) {
                online = false;
                long now = System.currentTimeMillis();
                if (now - lastDiscover > 30000) {
                    lastDiscover = now;
                    String found = discover();
                    if (found != null) {
                        prefs.edit().putString("url", found).apply();
                        base = found;
                    }
                }
                if (base == null || !ping(base)) { online = false; return; }
            }
            online = true;
            if (!pushQueue(base)) return;
            try {
                String v = new JSONObject(getText(base + "api/version")).getString("version");
                if (v.equals(remoteVersion) && complete) return;
                pull(base, v);
            } catch (IOException e) {
                online = false;
            } catch (Exception e) {
                error = "Eşitleme hatası: " + e.getMessage();
            }
        }
    }

    private boolean ping(String base) {
        try {
            getText(base + "api/info");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Kuyruğu sırayla gönderir. Ağ hatasında false döner. */
    private boolean pushQueue(String base) {
        JSONObject op;
        while ((op = store.peekOp()) != null) {
            try {
                int code = post(base + op.getString("path").substring(1), op.getJSONObject("body").toString());
                if (code >= 400) error = "PC bir değişikliği uygulayamadı (" + code + "), atlandı.";
                store.dropOp(op);
            } catch (IOException e) {
                online = false;
                return false;
            } catch (Exception e) {
                store.dropOp(op);
            }
        }
        return true;
    }

    private void pull(String base, String v) throws Exception {
        JSONArray albums = new JSONObject(getText(base + "api/albums")).getJSONArray("albums");
        JSONArray photos = new JSONArray(getText(base + "api/photos?all=1"));
        JSONArray trash = new JSONArray(getText(base + "api/trash"));
        Map<String, Store.Photo> remote = new HashMap<>();
        List<String> need = store.applyRemote(albums, photos, trash, remote);
        if (need == null) return; // bu arada yeni değişiklik yapıldı, sonraki turda
        complete = false;
        error = null;
        // çöp küçük resimleri
        for (int i = 0; i < trash.length(); i++) {
            JSONObject t = trash.getJSONObject(i);
            if (t.optBoolean("dir")) continue;
            File f = store.trashThumb(t.getString("id"));
            if (!f.exists()) {
                try { download(base + "trashthumb?id=" + enc(t.getString("id")), f); } catch (Exception ignored) { }
            }
        }
        store.bump();
        dlTotal = need.size();
        dlDone = 0;
        File tmpDir = new File(store.root, "tmp");
        tmpDir.mkdirs();
        for (String rel : need) {
            if (store.pending() > 0) { dlTotal = 0; return; }
            if (store.lib.getUsableSpace() < MIN_FREE) {
                error = "Projektörde yer kalmadı; " + (dlTotal - dlDone) + " fotoğraf indirilemedi.";
                break;
            }
            Store.Photo p = remote.get(rel);
            File view = new File(tmpDir, "v.jpg"), thumb = new File(tmpDir, "t.jpg");
            try {
                download(base + "view?p=" + enc(rel) + "&s=" + VIEW_SIZE, view);
                try { download(base + "thumb?p=" + enc(rel), thumb); } catch (Exception e) { thumb.delete(); }
                if (!store.putDownloaded(rel, p, view, thumb)) { dlTotal = 0; return; }
            } catch (IOException e) {
                if (!ping(base)) { online = false; dlTotal = 0; store.saveQuiet(); store.bump(); return; }
            }
            dlDone++;
            if (dlDone % 25 == 0) { store.saveQuiet(); store.bump(); }
        }
        store.save();
        dlTotal = 0;
        remoteVersion = v;
        complete = error == null;
        lastSync = System.currentTimeMillis();
        prefs.edit().putLong("lastSync", lastSync).apply();
        usedBytes = Store.dirSize(store.root);
    }

    // ------------------------------------------------------------ ağ
    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private static HttpURLConnection open(String u, int readTimeout) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(2500);
        c.setReadTimeout(readTimeout);
        c.setUseCaches(false);
        return c;
    }

    private static String getText(String u) throws IOException {
        HttpURLConnection c = open(u, 20000);
        try {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                return b.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    private static int post(String u, String body) throws IOException {
        HttpURLConnection c = open(u, 60000);
        try {
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(b.length);
            try (OutputStream o = c.getOutputStream()) { o.write(b); }
            return c.getResponseCode();
        } finally {
            c.disconnect();
        }
    }

    private static void download(String u, File dst) throws IOException {
        HttpURLConnection c = open(u, 60000);
        try {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            File tmp = new File(dst.getPath() + ".part");
            try (InputStream in = c.getInputStream(); FileOutputStream o = new FileOutputStream(tmp)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            }
            dst.delete();
            if (!tmp.renameTo(dst)) throw new IOException("kaydedilemedi");
        } finally {
            c.disconnect();
        }
    }

    /** PC'yi yerel ağda UDP yayını ile bulur. */
    String discover() {
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket();
            sock.setBroadcast(true);
            sock.setSoTimeout(1200);
            byte[] msg = "FOTOAYNA?".getBytes(StandardCharsets.UTF_8);
            InetAddress[] targets = broadcastTargets();
            for (int attempt = 0; attempt < 3; attempt++) {
                for (InetAddress t : targets) {
                    try { sock.send(new DatagramPacket(msg, msg.length, t, UDP_PORT)); } catch (Exception ignored) { }
                }
                try {
                    byte[] buf = new byte[256];
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    sock.receive(p);
                    String r = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8);
                    if (r.startsWith("FOTOAYNA:")) {
                        String[] parts = r.split(":");
                        String port = parts.length > 1 ? parts[1] : String.valueOf(HTTP_PORT);
                        return "http://" + p.getAddress().getHostAddress() + ":" + port + "/";
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (sock != null) sock.close();
        }
        return null;
    }

    private InetAddress[] broadcastTargets() {
        try {
            InetAddress all = InetAddress.getByName("255.255.255.255");
            WifiManager wm = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                DhcpInfo d = wm.getDhcpInfo();
                if (d != null && d.ipAddress != 0) {
                    int mask = d.netmask != 0 ? d.netmask : 0x00FFFFFF; // küçük-endian /24
                    int b = (d.ipAddress & mask) | ~mask;
                    byte[] q = {(byte) b, (byte) (b >> 8), (byte) (b >> 16), (byte) (b >> 24)};
                    return new InetAddress[]{InetAddress.getByAddress(q), all};
                }
            }
            return new InetAddress[]{all};
        } catch (Exception e) {
            return new InetAddress[0];
        }
    }
}
