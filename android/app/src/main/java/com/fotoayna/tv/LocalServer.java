package com.fotoayna.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Projektörün içinde çalışan küçük sunucu: PC sunucusuyla aynı adresleri yerel kopyadan sunar. */
public class LocalServer {
    public static final int PORT = 18765;
    private static LocalServer instance;

    private final Context ctx;
    private final Store store;
    private final ExecutorService pool = Executors.newFixedThreadPool(8);

    public static synchronized void start(Context c) {
        if (instance != null) return;
        instance = new LocalServer(c.getApplicationContext());
        new Thread(instance::loop, "fotoayna-http").start();
    }

    private LocalServer(Context c) {
        ctx = c;
        store = Store.get(c);
    }

    private void loop() {
        try (ServerSocket ss = new ServerSocket(PORT, 50, InetAddress.getByName("127.0.0.1"))) {
            while (true) {
                Socket s = ss.accept();
                pool.execute(() -> handle(s));
            }
        } catch (IOException e) {
            synchronized (LocalServer.class) { instance = null; }
        }
    }

    private void handle(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(15000);
            InputStream in = sock.getInputStream();
            String line = readLine(in);
            if (line == null) return;
            String[] rl = line.split(" ");
            if (rl.length < 2) return;
            String method = rl[0];
            int len = 0;
            String h;
            while ((h = readLine(in)) != null && !h.isEmpty()) {
                int c = h.indexOf(':');
                if (c > 0 && h.substring(0, c).trim().equalsIgnoreCase("content-length"))
                    len = Integer.parseInt(h.substring(c + 1).trim());
            }
            byte[] body = new byte[len];
            int off = 0, n;
            while (off < len && (n = in.read(body, off, len - off)) > 0) off += n;

            String target = rl[1];
            String path = target, query = "";
            int q = target.indexOf('?');
            if (q >= 0) { path = target.substring(0, q); query = target.substring(q + 1); }
            Map<String, String> qs = parseQuery(query);
            OutputStream out = new BufferedOutputStream(sock.getOutputStream());
            try {
                if (method.equals("GET")) get(path, qs, out);
                else post(path, new String(body, StandardCharsets.UTF_8), out);
            } catch (IllegalArgumentException e) {
                json(out, 400, new JSONObject().put("error", e.getMessage()).toString());
            } catch (Exception e) {
                json(out, 500, new JSONObject().put("error", String.valueOf(e.getMessage())).toString());
            }
            out.flush();
        } catch (Exception ignored) {
        }
    }

    private void get(String path, Map<String, String> q, OutputStream out) throws Exception {
        switch (path) {
            case "/":
            case "/index.html": {
                try (InputStream a = ctx.getAssets().open("index.html")) {
                    send(out, 200, "text/html; charset=utf-8", readAll(a), false);
                }
                return;
            }
            case "/api/info": {
                Sync sy = Sync.get(ctx);
                json(out, 200, new JSONObject().put("app", "FotoAyna").put("local", true)
                        .put("host", "Projektör kopyası").put("root", sy.pcLabel()).toString());
                return;
            }
            case "/api/version":
                json(out, 200, new JSONObject().put("version", store.version())
                        .put("sync", Sync.get(ctx).status()).toString());
                return;
            case "/api/albums":
                json(out, 200, store.albumsJson().toString());
                return;
            case "/api/photos":
                json(out, 200, store.photosJson(Store.clean(q.get("album")), "1".equals(q.get("all"))).toString());
                return;
            case "/api/trash":
                json(out, 200, store.trashJson());
                return;
            case "/view":
            case "/original": {
                String rel = Store.clean(q.get("p"));
                file(out, store.viewFile(rel));
                return;
            }
            case "/thumb": {
                String rel = Store.clean(q.get("p"));
                File t = store.thumbFile(rel);
                if (!t.exists()) makeThumb(store.viewFile(rel), t);
                file(out, t.exists() ? t : store.viewFile(rel));
                return;
            }
            case "/trashthumb": {
                String id = q.get("id");
                if (id == null || id.contains("/") || id.contains("..")) throw new IllegalArgumentException("Geçersiz");
                file(out, store.trashThumb(id));
                return;
            }
        }
        json(out, 404, "{\"error\":\"Bulunamadı\"}");
    }

    private void post(String path, String body, OutputStream out) throws Exception {
        JSONObject d = body.isEmpty() ? new JSONObject() : new JSONObject(body);
        JSONObject r = new JSONObject().put("ok", true);
        switch (path) {
            case "/api/rotate":
                store.rotate(d.getString("path"), d.optInt("deg", 90) > 0 ? 90 : -90);
                break;
            case "/api/delete":
                store.delete(d.getJSONArray("paths"));
                break;
            case "/api/move":
                store.move(d.getJSONArray("paths"), d.optString("album", ""));
                break;
            case "/api/album/create":
                r.put("path", store.createAlbum(d.getString("name"), d.optString("parent", "")));
                break;
            case "/api/album/rename":
                r.put("path", store.renameAlbum(d.getString("path"), d.getString("name")));
                break;
            case "/api/album/delete": {
                String p = Store.clean(d.getString("path"));
                if (p.isEmpty()) throw new IllegalArgumentException("Ana klasör silinemez");
                store.delete(new JSONArray().put(p));
                break;
            }
            case "/api/trash/restore":
                store.restore(d.getJSONArray("ids"));
                break;
            case "/api/trash/empty":
                store.emptyTrash(d.has("ids") ? d.getJSONArray("ids") : null);
                break;
            case "/api/sync/now":
                Sync.get(ctx).wake();
                break;
            default:
                json(out, 404, "{\"error\":\"Bulunamadı\"}");
                return;
        }
        Sync.get(ctx).wake();
        r.put("version", store.version());
        json(out, 200, r.toString());
    }

    // ------------------------------------------------------------ yardımcılar
    static void makeThumb(File src, File dst) {
        if (!src.exists()) return;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(src.getAbsolutePath(), o);
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= 400) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            Bitmap b = BitmapFactory.decodeFile(src.getAbsolutePath(), o);
            if (b == null) return;
            float k = 400f / Math.max(b.getWidth(), b.getHeight());
            if (k < 1) {
                Bitmap sc = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * k), Math.round(b.getHeight() * k), true);
                b.recycle();
                b = sc;
            }
            try (FileOutputStream f = new FileOutputStream(dst)) {
                b.compress(Bitmap.CompressFormat.JPEG, 85, f);
            }
            b.recycle();
        } catch (Exception ignored) {
        }
    }

    private static void file(OutputStream out, File f) throws IOException {
        if (!f.isFile()) { json(out, 404, "{\"error\":\"Dosya bulunamadı\"}"); return; }
        String head = "HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: " + f.length()
                + "\r\nCache-Control: max-age=86400\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static void json(OutputStream out, int code, String s) throws IOException {
        send(out, code, "application/json; charset=utf-8", s.getBytes(StandardCharsets.UTF_8), false);
    }

    private static void send(OutputStream out, int code, String type, byte[] b, boolean cache) throws IOException {
        String status = code == 200 ? "OK" : code == 404 ? "Not Found" : code == 400 ? "Bad Request" : "Error";
        String head = "HTTP/1.1 " + code + " " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + b.length
                + "\r\nCache-Control: " + (cache ? "max-age=86400" : "no-store") + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(b);
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 16384) throw new IOException("satır çok uzun");
        }
        if (c == -1 && b.size() == 0) return null;
        return b.toString("UTF-8");
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> m = new HashMap<>();
        for (String part : q.split("&")) {
            if (part.isEmpty()) continue;
            int e = part.indexOf('=');
            try {
                String k = URLDecoder.decode(e < 0 ? part : part.substring(0, e), "UTF-8");
                String v = e < 0 ? "" : URLDecoder.decode(part.substring(e + 1), "UTF-8");
                m.put(k, v);
            } catch (Exception ignored) {
            }
        }
        return m;
    }
}
