package com.fotoayna.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Projektördeki yerel fotoğraf kopyası. Arayüz her zaman buradan okur; PC kapalıyken
 * yapılan değişiklikler hem burada hemen uygulanır hem de PC için kuyruğa yazılır.
 */
public class Store {
    private static Store instance;

    public static synchronized Store get(Context c) {
        if (instance == null) instance = new Store(c.getApplicationContext());
        return instance;
    }

    public static class Photo {
        long t, s, d;   // d: çekim tarihi
        Photo(long t, long s, long d) { this.t = t; this.s = s; this.d = d; }
    }

    final File root, lib, thumbs, trashDir;
    private final File stateFile, queueFile;
    final LinkedHashMap<String, Photo> photos = new LinkedHashMap<>();
    final TreeSet<String> albums = new TreeSet<>();
    JSONArray trash = new JSONArray();   // PC'nin çöpü + yerelde silinip henüz gönderilmeyenler
    JSONArray queue = new JSONArray();   // PC'ye gönderilecek işlemler
    private long version;

    private Store(Context c) {
        root = new File(c.getFilesDir(), "foto");
        lib = new File(root, "lib");
        thumbs = new File(root, "thumbs");
        trashDir = new File(root, "trash");
        lib.mkdirs(); thumbs.mkdirs(); trashDir.mkdirs();
        stateFile = new File(root, "state.json");
        queueFile = new File(root, "queue.json");
        version = System.currentTimeMillis();
        load();
    }

    // ------------------------------------------------------------ kalıcılık
    private void load() {
        try {
            JSONObject st = new JSONObject(readText(stateFile));
            JSONObject ps = st.optJSONObject("photos");
            if (ps != null) {
                JSONArray names = ps.names();
                for (int i = 0; names != null && i < names.length(); i++) {
                    String k = names.getString(i);
                    JSONArray v = ps.getJSONArray(k);
                    photos.put(k, new Photo(v.getLong(0), v.getLong(1), v.length() > 2 ? v.getLong(2) : v.getLong(0)));
                }
            }
            JSONArray al = st.optJSONArray("albums");
            for (int i = 0; al != null && i < al.length(); i++) albums.add(al.getString(i));
            JSONArray tr = st.optJSONArray("trash");
            if (tr != null) trash = tr;
        } catch (Exception ignored) {
        }
        try {
            queue = new JSONArray(readText(queueFile));
        } catch (Exception ignored) {
        }
    }

    synchronized void save() {
        try {
            JSONObject st = new JSONObject();
            JSONObject ps = new JSONObject();
            for (Map.Entry<String, Photo> e : photos.entrySet())
                ps.put(e.getKey(), new JSONArray().put(e.getValue().t).put(e.getValue().s).put(e.getValue().d));
            st.put("photos", ps);
            st.put("albums", new JSONArray(albums));
            st.put("trash", trash);
            writeText(stateFile, st.toString());
            writeText(queueFile, queue.toString());
        } catch (Exception ignored) {
        }
        version++;
    }

    synchronized String version() { return Long.toString(version, 36); }

    /** Toplu indirmede arayüzü her dosyada yenilememek için sürümü artırmadan kaydeder. */
    synchronized void saveQuiet() {
        long v = version;
        save();
        version = v;
    }

    synchronized void bump() { version++; }

    // ------------------------------------------------------------ yollar
    static String clean(String rel) {
        if (rel == null) return "";
        rel = rel.replace('\\', '/');
        while (rel.startsWith("/")) rel = rel.substring(1);
        while (rel.endsWith("/")) rel = rel.substring(0, rel.length() - 1);
        for (String seg : rel.split("/"))
            if (seg.equals("..") || seg.startsWith(".fotoayna")) throw new IllegalArgumentException("Geçersiz yol");
        return rel;
    }

    static String parent(String rel) {
        int i = rel.lastIndexOf('/');
        return i < 0 ? "" : rel.substring(0, i);
    }

    static String base(String rel) {
        int i = rel.lastIndexOf('/');
        return i < 0 ? rel : rel.substring(i + 1);
    }

    static String join(String dir, String name) { return dir.isEmpty() ? name : dir + "/" + name; }

    static boolean under(String rel, String dir) { return rel.startsWith(dir + "/"); }

    File viewFile(String rel) { return new File(lib, rel); }

    File thumbFile(String rel) { return new File(thumbs, sha1(rel) + ".jpg"); }

    File trashThumb(String id) { return new File(trashDir, id + ".jpg"); }

    static String cleanName(String name) {
        name = name == null ? "" : name.trim();
        for (char ch : "<>:\"/\\|?*".toCharArray()) name = name.replace(String.valueOf(ch), "");
        if (name.isEmpty() || name.startsWith(".")) throw new IllegalArgumentException("Geçersiz ad");
        return name.length() > 120 ? name.substring(0, 120) : name;
    }

    // ------------------------------------------------------------ okuma (arayüz)
    synchronized JSONObject albumsJson() throws JSONException {
        Map<String, int[]> count = new HashMap<>();
        Map<String, String> cover = new HashMap<>();
        Map<String, Long> coverT = new HashMap<>();
        TreeSet<String> all = new TreeSet<>(albums);
        for (Map.Entry<String, Photo> e : photos.entrySet()) {
            String a = parent(e.getKey());
            all.add(a);
            int[] c = count.get(a);
            if (c == null) count.put(a, c = new int[1]);
            c[0]++;
            Long ct = coverT.get(a);
            if (ct == null || e.getValue().t > ct) { coverT.put(a, e.getValue().t); cover.put(a, e.getKey()); }
        }
        // üst klasörleri de listeye ekle
        for (String a : new ArrayList<>(all)) {
            String p = a;
            while (!p.isEmpty()) { p = parent(p); all.add(p); }
        }
        List<String> sorted = new ArrayList<>(all);
        sorted.sort((x, y) -> {
            if (x.isEmpty() != y.isEmpty()) return x.isEmpty() ? -1 : 1;
            return x.toLowerCase().compareTo(y.toLowerCase());
        });
        JSONArray out = new JSONArray();
        for (String a : sorted) {
            int n = count.containsKey(a) ? count.get(a)[0] : 0;
            if (a.isEmpty() && n == 0) continue;
            JSONObject o = new JSONObject();
            o.put("path", a);
            o.put("name", a.isEmpty() ? "Genel" : base(a));
            o.put("full", a.isEmpty() ? "Genel (ana klasör)" : a);
            o.put("count", n);
            o.put("cover", cover.containsKey(a) ? cover.get(a) : JSONObject.NULL);
            out.put(o);
        }
        return new JSONObject().put("albums", out).put("total", photos.size()).put("version", version());
    }

    synchronized JSONArray photosJson(String album, boolean all) throws JSONException {
        JSONArray out = new JSONArray();
        for (Map.Entry<String, Photo> e : photos.entrySet()) {
            String k = e.getKey();
            if (!all && !parent(k).equals(album)) continue;
            Photo p = e.getValue();
            out.put(new JSONObject().put("p", k).put("n", base(k)).put("t", p.t).put("s", p.s).put("d", p.d));
        }
        return out;
    }

    synchronized String trashJson() { return trash.toString(); }

    /** Ekran koruyucu için fotoğraf listesi (album null = hepsi). */
    synchronized List<String> photoList(String album) {
        List<String> out = new ArrayList<>();
        for (String k : photos.keySet()) if (album == null || parent(k).equals(album)) out.add(k);
        return out;
    }

    synchronized boolean hasPhoto(String rel) { return photos.containsKey(rel); }

    // ------------------------------------------------------------ kuyruk
    private void enqueue(String path, JSONObject body) throws JSONException {
        queue.put(new JSONObject().put("path", path).put("body", body));
    }

    synchronized int pending() { return queue.length(); }

    synchronized JSONObject peekOp() { return queue.length() > 0 ? queue.optJSONObject(0) : null; }

    synchronized void dropOp(JSONObject op) {
        if (queue.length() > 0 && queue.optJSONObject(0) == op) {
            queue.remove(0);
            save();
        }
    }

    // ------------------------------------------------------------ değişiklikler (arayüzden)
    synchronized void rotate(String rel, int deg) throws Exception {
        rel = clean(rel);
        if (!photos.containsKey(rel)) throw new IllegalArgumentException("Fotoğraf bulunamadı");
        rotateFile(viewFile(rel), deg, 92);
        rotateFile(thumbFile(rel), deg, 85);
        Photo p = photos.get(rel);
        p.t = System.currentTimeMillis() / 1000; // arayüz yeni resmi yüklesin
        enqueue("/api/rotate", new JSONObject().put("path", rel).put("deg", deg));
        save();
    }

    private static void rotateFile(File f, int deg, int q) throws IOException {
        if (!f.exists()) return;
        Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
        if (b == null) return;
        Matrix m = new Matrix();
        m.postRotate(deg);
        Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        b.recycle();
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            r.compress(Bitmap.CompressFormat.JPEG, q, o);
        }
        r.recycle();
        if (!tmp.renameTo(f)) throw new IOException("Kaydedilemedi");
    }

    synchronized void delete(JSONArray paths) throws Exception {
        JSONArray sent = new JSONArray(), ids = new JSONArray();
        for (int i = 0; i < paths.length(); i++) {
            String rel = clean(paths.getString(i));
            if (rel.isEmpty()) continue;
            String id = "L" + UUID.randomUUID().toString().replace("-", "").substring(0, 11);
            File holder = new File(trashDir, id);
            holder.mkdirs();
            JSONArray entries = new JSONArray();
            boolean isDir;
            if (photos.containsKey(rel)) {
                isDir = false;
                stash(rel, holder, entries);
                File th = new File(holder, "0.thumb");
                if (th.exists()) copy(th, trashThumb(id));
            } else if (albums.contains(rel) || hasUnder(rel)) {
                isDir = true;
                for (String k : new ArrayList<>(photos.keySet())) if (under(k, rel)) stash(k, holder, entries);
                JSONArray subAlbums = new JSONArray();
                for (String a : new ArrayList<>(albums))
                    if (a.equals(rel) || under(a, rel)) { subAlbums.put(a); albums.remove(a); }
                holder.setLastModified(System.currentTimeMillis());
                writeText(new File(holder, "albums.json"), subAlbums.toString());
                deleteTree(viewFile(rel));
            } else {
                deleteTree(holder);
                continue;
            }
            JSONObject item = new JSONObject().put("id", id).put("orig", rel)
                    .put("stored", base(rel)).put("time", System.currentTimeMillis() / 1000)
                    .put("dir", isDir).put("local", true).put("entries", entries);
            trash.put(item);
            sent.put(rel);
            ids.put(id);
        }
        if (sent.length() > 0) enqueue("/api/delete", new JSONObject().put("paths", sent).put("_localIds", ids));
        save();
    }

    private boolean hasUnder(String dir) {
        for (String k : photos.keySet()) if (under(k, dir)) return true;
        return false;
    }

    /** Fotoğrafı (görüntü + küçük resim) çöp klasörüne taşır, dizinden çıkarır. */
    private void stash(String rel, File holder, JSONArray entries) throws JSONException {
        Photo p = photos.remove(rel);
        int n = entries.length();
        File v = viewFile(rel), th = thumbFile(rel);
        if (v.exists()) v.renameTo(new File(holder, n + ".view"));
        if (th.exists()) th.renameTo(new File(holder, n + ".thumb"));
        entries.put(new JSONObject().put("rel", rel).put("t", p == null ? 0 : p.t).put("s", p == null ? 0 : p.s)
                .put("d", p == null ? 0 : p.d));
    }

    synchronized void restore(JSONArray ids) throws Exception {
        JSONArray remote = new JSONArray();
        for (int i = 0; i < ids.length(); i++) {
            String id = ids.getString(i);
            int idx = trashIndex(id);
            if (idx < 0) continue;
            JSONObject item = trash.getJSONObject(idx);
            if (item.optBoolean("local")) {
                removeFromDeleteOp(item.getString("orig"), id);
                File holder = new File(trashDir, id);
                JSONArray entries = item.optJSONArray("entries");
                for (int j = 0; entries != null && j < entries.length(); j++) {
                    JSONObject e = entries.getJSONObject(j);
                    String rel = e.getString("rel");
                    File v = viewFile(rel);
                    v.getParentFile().mkdirs();
                    new File(holder, j + ".view").renameTo(v);
                    new File(holder, j + ".thumb").renameTo(thumbFile(rel));
                    photos.put(rel, new Photo(e.getLong("t"), e.getLong("s"), e.has("d") ? e.getLong("d") : e.getLong("t")));
                }
                try {
                    JSONArray al = new JSONArray(readText(new File(holder, "albums.json")));
                    for (int j = 0; j < al.length(); j++) albums.add(al.getString(j));
                } catch (Exception ignored) {
                }
                deleteTree(holder);
            } else {
                remote.put(id);
            }
            trashThumb(id).delete();
            trash.remove(idx);
        }
        if (remote.length() > 0) enqueue("/api/trash/restore", new JSONObject().put("ids", remote));
        save();
    }

    synchronized void emptyTrash(JSONArray ids) throws Exception {
        JSONArray remote = new JSONArray();
        boolean all = ids == null;
        for (int i = trash.length() - 1; i >= 0; i--) {
            JSONObject item = trash.getJSONObject(i);
            String id = item.getString("id");
            if (!all && !contains(ids, id)) continue;
            if (item.optBoolean("local")) {
                makePermanent(item.getString("orig"), id);
                deleteTree(new File(trashDir, id));
            } else {
                remote.put(id);
            }
            trashThumb(id).delete();
            trash.remove(i);
        }
        if (all) enqueue("/api/trash/empty", new JSONObject());
        else if (remote.length() > 0) enqueue("/api/trash/empty", new JSONObject().put("ids", remote));
        save();
    }

    private int trashIndex(String id) {
        for (int i = 0; i < trash.length(); i++)
            if (id.equals(trash.optJSONObject(i).optString("id"))) return i;
        return -1;
    }

    private static boolean contains(JSONArray a, String s) {
        for (int i = 0; i < a.length(); i++) if (s.equals(a.optString(i))) return true;
        return false;
    }

    /** Henüz gönderilmemiş silme işleminden bu yolu çıkarır (geri yüklemede). */
    private void removeFromDeleteOp(String rel, String localId) throws JSONException {
        for (int i = 0; i < queue.length(); i++) {
            JSONObject op = queue.getJSONObject(i);
            JSONObject b = op.getJSONObject("body");
            JSONArray ids = b.optJSONArray("_localIds");
            if (!"/api/delete".equals(op.getString("path")) || ids == null || !contains(ids, localId)) continue;
            JSONArray np = new JSONArray(), ni = new JSONArray();
            JSONArray ps = b.getJSONArray("paths");
            for (int j = 0; j < ps.length(); j++)
                if (!localId.equals(ids.optString(j))) { np.put(ps.get(j)); ni.put(ids.get(j)); }
            if (np.length() == 0) queue.remove(i);
            else { b.put("paths", np); b.put("_localIds", ni); }
            return;
        }
    }

    /** Henüz gönderilmemiş silmeyi kalıcı silmeye çevirir (çöpü boşaltmada). */
    private void makePermanent(String rel, String localId) throws JSONException {
        for (int i = 0; i < queue.length(); i++) {
            JSONObject op = queue.getJSONObject(i);
            JSONObject b = op.getJSONObject("body");
            JSONArray ids = b.optJSONArray("_localIds");
            if (!"/api/delete".equals(op.getString("path")) || ids == null || !contains(ids, localId)) continue;
            removeFromDeleteOp(rel, localId);
            JSONObject perm = new JSONObject().put("path", "/api/delete")
                    .put("body", new JSONObject().put("paths", new JSONArray().put(rel)).put("permanent", true));
            // aynı sıraya yerleştir
            JSONArray nq = new JSONArray();
            boolean placed = false;
            for (int j = 0; j < queue.length(); j++) {
                if (j == i && !placed) { nq.put(perm); placed = true; }
                nq.put(queue.get(j));
            }
            if (!placed) nq.put(perm);
            queue = nq;
            return;
        }
    }

    synchronized void move(JSONArray paths, String album) throws Exception {
        album = clean(album);
        JSONArray sent = new JSONArray();
        for (int i = 0; i < paths.length(); i++) {
            String rel = clean(paths.getString(i));
            if (!photos.containsKey(rel) || parent(rel).equals(album)) continue;
            String dest = uniqueRel(join(album, base(rel)));
            renamePhoto(rel, dest);
            sent.put(rel);
        }
        albums.add(album);
        if (sent.length() > 0) enqueue("/api/move", new JSONObject().put("paths", sent).put("album", album));
        save();
    }

    private String uniqueRel(String rel) {
        if (!photos.containsKey(rel)) return rel;
        String b = rel, ext = "";
        int dot = base(rel).lastIndexOf('.');
        if (dot > 0) { int cut = rel.length() - (base(rel).length() - dot); b = rel.substring(0, cut); ext = rel.substring(cut); }
        for (int i = 2; ; i++) if (!photos.containsKey(b + " (" + i + ")" + ext)) return b + " (" + i + ")" + ext;
    }

    private void renamePhoto(String from, String to) {
        Photo p = photos.remove(from);
        File v = viewFile(from), nv = viewFile(to);
        nv.getParentFile().mkdirs();
        v.renameTo(nv);
        thumbFile(from).renameTo(thumbFile(to));
        photos.put(to, p);
    }

    synchronized String createAlbum(String name, String parentRel) throws Exception {
        String p = join(clean(parentRel), cleanName(name));
        if (albums.contains(p) || hasUnder(p)) throw new IllegalArgumentException("Bu adla albüm zaten var");
        albums.add(p);
        viewFile(p).mkdirs();
        enqueue("/api/album/create", new JSONObject().put("name", base(p)).put("parent", parent(p)));
        save();
        return p;
    }

    synchronized String renameAlbum(String rel, String name) throws Exception {
        rel = clean(rel);
        if (rel.isEmpty()) throw new IllegalArgumentException("Ana klasör yeniden adlandırılamaz");
        String dest = join(parent(rel), cleanName(name));
        if (albums.contains(dest) || hasUnder(dest)) throw new IllegalArgumentException("Bu adla albüm zaten var");
        for (String k : new ArrayList<>(photos.keySet()))
            if (under(k, rel)) {
                String nk = dest + k.substring(rel.length());
                File t = thumbFile(k);
                t.renameTo(thumbFile(nk));
                photos.put(nk, photos.remove(k));
            }
        for (String a : new ArrayList<>(albums))
            if (a.equals(rel) || under(a, rel)) { albums.remove(a); albums.add(dest + a.substring(rel.length())); }
        File src = viewFile(rel), dst = viewFile(dest);
        dst.getParentFile().mkdirs();
        src.renameTo(dst);
        enqueue("/api/album/rename", new JSONObject().put("path", rel).put("name", base(dest)));
        save();
        return dest;
    }

    // ------------------------------------------------------------ eşitleme (Sync çağırır)
    /**
     * PC'nin güncel listesini uygular. Kuyrukta bekleyen işlem varsa hiçbir şey yapmaz
     * (önce o işlemlerin PC'ye gitmesi gerekir). İndirilmesi gereken yolları döndürür.
     */
    synchronized List<String> applyRemote(JSONArray remoteAlbums, JSONArray remotePhotos, JSONArray remoteTrash,
                                          Map<String, Photo> remoteMap) throws JSONException {
        if (queue.length() > 0) return null;
        albums.clear();
        for (int i = 0; i < remoteAlbums.length(); i++) albums.add(remoteAlbums.getJSONObject(i).getString("path"));
        for (int i = 0; i < remotePhotos.length(); i++) {
            JSONObject p = remotePhotos.getJSONObject(i);
            long t = p.getLong("t");
            remoteMap.put(p.getString("p"), new Photo(t, p.getLong("s"), p.has("d") ? p.getLong("d") : t));
        }
        // PC'de olmayanları sil
        for (String k : new ArrayList<>(photos.keySet())) {
            if (!remoteMap.containsKey(k)) {
                photos.remove(k);
                viewFile(k).delete();
                thumbFile(k).delete();
            }
        }
        // Çöp: artık PC'ninki geçerli; yerel bekleyenler gönderilmiş durumda
        TreeSet<String> keepIds = new TreeSet<>();
        for (int i = 0; i < remoteTrash.length(); i++) keepIds.add(remoteTrash.getJSONObject(i).getString("id"));
        File[] tf = trashDir.listFiles();
        for (int i = 0; tf != null && i < tf.length; i++) {
            String n = tf[i].getName().replace(".jpg", "");
            if (!keepIds.contains(n)) deleteTree(tf[i]);
        }
        trash = remoteTrash;
        removeEmptyDirs(lib);
        List<String> need = new ArrayList<>();
        for (Map.Entry<String, Photo> e : remoteMap.entrySet()) {
            Photo l = photos.get(e.getKey());
            if (l != null) l.d = e.getValue().d;
            if (l == null || l.t != e.getValue().t || l.s != e.getValue().s || !viewFile(e.getKey()).exists())
                need.add(e.getKey());
        }
        save();
        return need;
    }

    /** İndirilen dosyayı yerine koyar; arada kullanıcı işlem yaptıysa false döner. */
    synchronized boolean putDownloaded(String rel, Photo p, File view, File thumb) {
        if (queue.length() > 0) return false;
        File v = viewFile(rel);
        v.getParentFile().mkdirs();
        if (!view.renameTo(v)) return false;
        if (thumb != null && thumb.exists()) thumb.renameTo(thumbFile(rel));
        photos.put(rel, p);
        return true;
    }

    // ------------------------------------------------------------ yardımcılar
    private static void removeEmptyDirs(File d) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) if (f.isDirectory()) { removeEmptyDirs(f); f.delete(); }
    }

    static void deleteTree(File f) {
        File[] fs = f.listFiles();
        if (fs != null) for (File c : fs) deleteTree(c);
        f.delete();
    }

    static long dirSize(File f) {
        if (f.isFile()) return f.length();
        long n = 0;
        File[] fs = f.listFiles();
        if (fs != null) for (File c : fs) n += dirSize(c);
        return n;
    }

    static void copy(File a, File b) {
        try (FileInputStream in = new FileInputStream(a); FileOutputStream out = new FileOutputStream(b)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (IOException ignored) {
        }
    }

    static String readText(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            return new String(b, 0, off, StandardCharsets.UTF_8);
        }
    }

    static void writeText(File f, String s) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(s.getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(f)) throw new IOException("yazılamadı");
    }

    static String sha1(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
