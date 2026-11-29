"""FotoAyna - PC sunucusu.

Bir klasördeki fotoğrafları yerel ağda yayınlar. Aynı arayüz hem PC tarayıcısında
hem de projektördeki (Android TV) FotoAyna uygulamasında açılır. Hangisinde
değişiklik yapılırsa yapılsın gerçek klasör değişir; diğeri birkaç saniye içinde
kendini yeniler.
"""
import hashlib
import io
import json
import os
import shutil
import socket
import sys
import threading
import time
import urllib.parse
import uuid
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from PIL import Image, ImageOps

try:  # iPhone HEIC fotoğrafları için (varsa)
    import pillow_heif

    pillow_heif.register_heif_opener()
    HEIC = True
except Exception:  # pragma: no cover
    HEIC = False

APP = "FotoAyna"
HTTP_PORT = 8765
UDP_PORT = 8766
META_DIR = ".fotoayna"
IMG_EXT = {".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".tif", ".tiff"}
if HEIC:
    IMG_EXT |= {".heic", ".heif"}


def resource_dir():
    base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    return os.path.join(base, "web")


def config_path():
    base = os.environ.get("APPDATA") or os.path.expanduser("~/.config")
    d = os.path.join(base, APP)
    os.makedirs(d, exist_ok=True)
    return os.path.join(d, "config.json")


def load_config():
    try:
        with open(config_path(), encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {}


def save_config(cfg):
    with open(config_path(), "w", encoding="utf-8") as f:
        json.dump(cfg, f, ensure_ascii=False, indent=2)


def choose_folder():
    try:
        import tkinter
        from tkinter import filedialog

        r = tkinter.Tk()
        r.withdraw()
        r.attributes("-topmost", True)
        p = filedialog.askdirectory(title="FotoAyna - Fotoğraf klasörünü seç")
        r.destroy()
        return p or None
    except Exception:
        p = input("Fotoğraf klasörünün yolunu yaz: ").strip().strip('"')
        return p or None


def local_ips():
    ips = set()
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("10.255.255.255", 1))
        ips.add(s.getsockname()[0])
        s.close()
    except Exception:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ips.add(info[4][0])
    except Exception:
        pass
    return sorted(i for i in ips if not i.startswith("127."))


class Library:
    """Klasörü tarar, değişiklikleri izler, işlemleri yapar."""

    def __init__(self, root):
        self.root = os.path.abspath(root)
        self.meta = os.path.join(self.root, META_DIR)
        self.cache = os.path.join(self.meta, "cache")
        self.trash = os.path.join(self.meta, "cop")
        os.makedirs(self.cache, exist_ok=True)
        os.makedirs(self.trash, exist_ok=True)
        self._hide(self.meta)
        self.lock = threading.RLock()
        self.index = {"albums": {}, "version": ""}
        self.wake = threading.Event()
        self.rescan()
        threading.Thread(target=self._watch, daemon=True).start()

    @staticmethod
    def _hide(path):
        if os.name == "nt":
            try:
                import ctypes

                ctypes.windll.kernel32.SetFileAttributesW(path, 0x02)
            except Exception:
                pass

    # ---------- yol güvenliği ----------
    def abs(self, rel):
        rel = (rel or "").replace("\\", "/").strip("/")
        p = os.path.abspath(os.path.join(self.root, rel))
        if p != self.root and not p.startswith(self.root + os.sep):
            raise ValueError("Geçersiz yol")
        if META_DIR in rel.split("/"):
            raise ValueError("Geçersiz yol")
        return p

    def rel(self, p):
        r = os.path.relpath(p, self.root).replace("\\", "/")
        return "" if r == "." else r

    # ---------- tarama ----------
    def rescan(self):
        albums = {}
        h = hashlib.sha1()
        for dirpath, dirnames, filenames in os.walk(self.root):
            dirnames[:] = sorted(d for d in dirnames if not d.startswith("."))
            rel_dir = self.rel(dirpath)
            photos = []
            for fn in filenames:
                if os.path.splitext(fn)[1].lower() not in IMG_EXT:
                    continue
                fp = os.path.join(dirpath, fn)
                try:
                    st = os.stat(fp)
                except OSError:
                    continue
                rp = (rel_dir + "/" + fn) if rel_dir else fn
                photos.append({"p": rp, "n": fn, "t": int(st.st_mtime), "s": st.st_size})
                h.update(f"{rp}|{st.st_mtime_ns}|{st.st_size}\n".encode())
            albums[rel_dir] = photos
            h.update(f"D:{rel_dir}\n".encode())
        try:
            with open(os.path.join(self.trash, "manifest.json"), encoding="utf-8") as f:
                h.update(f.read().encode())
        except Exception:
            pass
        with self.lock:
            self.index = {"albums": albums, "version": h.hexdigest()[:16]}

    def _watch(self):
        while True:
            self.wake.wait(3)
            self.wake.clear()
            try:
                self.rescan()
            except Exception as e:
                print("Tarama hatası:", e)

    def changed(self):
        self.rescan()

    # ---------- okuma ----------
    def album_list(self):
        with self.lock:
            albums = self.index["albums"]
            out = []
            for name, photos in albums.items():
                if name == "" and not photos:
                    continue
                cover = max(photos, key=lambda x: x["t"])["p"] if photos else None
                out.append({
                    "path": name,
                    "name": name.split("/")[-1] if name else "Genel",
                    "full": name or "Genel (ana klasör)",
                    "count": len(photos),
                    "cover": cover,
                })
            out.sort(key=lambda a: (a["path"] != "", a["path"].lower()))
            total = sum(len(p) for p in albums.values())
            return {"albums": out, "total": total, "version": self.index["version"]}

    def photos(self, album, all_=False):
        with self.lock:
            if all_:
                res = [p for ps in self.index["albums"].values() for p in ps]
            else:
                res = list(self.index["albums"].get(album, []))
        return res

    def image_bytes(self, rel, size):
        fp = self.abs(rel)
        st = os.stat(fp)
        key = hashlib.sha1(f"{rel}|{st.st_mtime_ns}|{st.st_size}|{size}".encode()).hexdigest()
        cp = os.path.join(self.cache, key + ".jpg")
        if os.path.exists(cp):
            with open(cp, "rb") as f:
                return f.read()
        with Image.open(fp) as im:
            im = ImageOps.exif_transpose(im)
            im.thumbnail((size, size), Image.LANCZOS)
            if im.mode not in ("RGB", "L"):
                bg = Image.new("RGB", im.size, (0, 0, 0))
                im = im.convert("RGBA")
                bg.paste(im, mask=im.split()[-1])
                im = bg
            buf = io.BytesIO()
            im.save(buf, "JPEG", quality=85 if size <= 600 else 92)
        data = buf.getvalue()
        try:
            with open(cp, "wb") as f:
                f.write(data)
        except OSError:
            pass
        return data

    # ---------- değiştirme ----------
    def rotate(self, rel, deg):
        fp = self.abs(rel)
        with Image.open(fp) as im:
            fmt = im.format
            info_icc = im.info.get("icc_profile")
            exif = im.getexif()
            im = ImageOps.exif_transpose(im)
            im = im.rotate(-deg, expand=True)
            exif[0x0112] = 1
            kwargs = {}
            if fmt == "JPEG":
                kwargs = {"quality": 95, "exif": exif.tobytes()}
            elif fmt in ("WEBP", "HEIF"):
                kwargs = {"quality": 95}
            if info_icc:
                kwargs["icc_profile"] = info_icc
            tmp = fp + ".tmp"
            im.save(tmp, fmt, **kwargs)
        os.replace(tmp, fp)
        self.changed()

    def _manifest(self):
        mp = os.path.join(self.trash, "manifest.json")
        try:
            with open(mp, encoding="utf-8") as f:
                return json.load(f)
        except Exception:
            return []

    def _save_manifest(self, m):
        with open(os.path.join(self.trash, "manifest.json"), "w", encoding="utf-8") as f:
            json.dump(m, f, ensure_ascii=False, indent=1)

    def delete(self, rels, permanent=False):
        if permanent:
            for rel in rels:
                fp = self.abs(rel)
                if fp == self.root or not os.path.exists(fp):
                    continue
                if os.path.isdir(fp):
                    shutil.rmtree(fp, ignore_errors=True)
                else:
                    os.remove(fp)
            self.changed()
            return
        with self.lock:
            m = self._manifest()
            for rel in rels:
                fp = self.abs(rel)
                if not os.path.exists(fp) or fp == self.root:
                    continue
                tid = uuid.uuid4().hex[:12]
                dest = os.path.join(self.trash, tid + "_" + os.path.basename(fp))
                shutil.move(fp, dest)
                m.append({"id": tid, "orig": rel, "stored": os.path.basename(dest),
                          "time": int(time.time()), "dir": os.path.isdir(dest)})
            self._save_manifest(m)
        self.changed()

    def trash_list(self):
        return sorted(self._manifest(), key=lambda x: -x["time"])

    def trash_file(self, tid):
        for it in self._manifest():
            if it["id"] == tid and not it.get("dir"):
                return os.path.join(self.trash, it["stored"])
        raise FileNotFoundError

    def restore(self, ids):
        with self.lock:
            m = self._manifest()
            keep = []
            for it in m:
                if it["id"] in ids:
                    src = os.path.join(self.trash, it["stored"])
                    dest = self.unique(self.abs(it["orig"]))
                    os.makedirs(os.path.dirname(dest), exist_ok=True)
                    if os.path.exists(src):
                        shutil.move(src, dest)
                else:
                    keep.append(it)
            self._save_manifest(keep)
        self.changed()

    def empty_trash(self, ids=None):
        with self.lock:
            m = self._manifest()
            keep = []
            for it in m:
                if ids is None or it["id"] in ids:
                    src = os.path.join(self.trash, it["stored"])
                    if os.path.isdir(src):
                        shutil.rmtree(src, ignore_errors=True)
                    elif os.path.exists(src):
                        os.remove(src)
                else:
                    keep.append(it)
            self._save_manifest(keep)
        self.changed()

    @staticmethod
    def unique(path):
        if not os.path.exists(path):
            return path
        base, ext = os.path.splitext(path)
        i = 2
        while os.path.exists(f"{base} ({i}){ext}"):
            i += 1
        return f"{base} ({i}){ext}"

    @staticmethod
    def clean_name(name):
        name = (name or "").strip()
        for ch in '<>:"/\\|?*':
            name = name.replace(ch, "")
        if not name or name.startswith("."):
            raise ValueError("Geçersiz ad")
        return name[:120]

    def move(self, rels, album):
        dest_dir = self.abs(album)
        os.makedirs(dest_dir, exist_ok=True)
        for rel in rels:
            fp = self.abs(rel)
            if os.path.dirname(fp) == dest_dir:
                continue
            shutil.move(fp, self.unique(os.path.join(dest_dir, os.path.basename(fp))))
        self.changed()

    def create_album(self, name, parent=""):
        p = os.path.join(self.abs(parent), self.clean_name(name))
        if os.path.exists(p):
            raise ValueError("Bu adla albüm zaten var")
        os.makedirs(p)
        self.changed()
        return self.rel(p)

    def rename_album(self, rel, new):
        if not rel:
            raise ValueError("Ana klasör yeniden adlandırılamaz")
        src = self.abs(rel)
        dest = os.path.join(os.path.dirname(src), self.clean_name(new))
        if os.path.exists(dest):
            raise ValueError("Bu adla albüm zaten var")
        os.rename(src, dest)
        self.changed()
        return self.rel(dest)

    def delete_album(self, rel):
        if not rel:
            raise ValueError("Ana klasör silinemez")
        self.delete([rel])


LIB = None


class Handler(BaseHTTPRequestHandler):
    server_version = "FotoAyna/1.0"

    def log_message(self, fmt, *args):
        pass

    def send(self, code, body, ctype="application/json; charset=utf-8", cache=False):
        if isinstance(body, (dict, list)):
            body = json.dumps(body, ensure_ascii=False).encode()
        elif isinstance(body, str):
            body = body.encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "max-age=86400" if cache else "no-store")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        q = {k: v[0] for k, v in urllib.parse.parse_qs(u.query).items()}
        try:
            if u.path in ("/", "/index.html"):
                with open(os.path.join(resource_dir(), "index.html"), "rb") as f:
                    return self.send(200, f.read(), "text/html; charset=utf-8")
            if u.path == "/api/info":
                return self.send(200, {"app": APP, "host": socket.gethostname(),
                                       "root": LIB.root, "heic": HEIC})
            if u.path == "/api/version":
                return self.send(200, {"version": LIB.index["version"]})
            if u.path == "/api/albums":
                return self.send(200, LIB.album_list())
            if u.path == "/api/photos":
                return self.send(200, LIB.photos(q.get("album", ""), q.get("all") == "1"))
            if u.path == "/api/trash":
                return self.send(200, LIB.trash_list())
            if u.path in ("/thumb", "/view"):
                size = 400 if u.path == "/thumb" else int(q.get("s", 2560))
                size = max(100, min(size, 4096))
                return self.send(200, LIB.image_bytes(q["p"], size), "image/jpeg", cache=True)
            if u.path == "/trashthumb":
                fp = LIB.trash_file(q["id"])
                with Image.open(fp) as im:
                    im = ImageOps.exif_transpose(im).convert("RGB")
                    im.thumbnail((400, 400))
                    buf = io.BytesIO()
                    im.save(buf, "JPEG", quality=80)
                return self.send(200, buf.getvalue(), "image/jpeg", cache=True)
            if u.path == "/original":
                fp = LIB.abs(q["p"])
                with open(fp, "rb") as f:
                    return self.send(200, f.read(), "application/octet-stream")
            self.send(404, {"error": "Bulunamadı"})
        except FileNotFoundError:
            self.send(404, {"error": "Dosya bulunamadı"})
        except Exception as e:
            self.send(500, {"error": str(e)})

    def do_POST(self):
        u = urllib.parse.urlparse(self.path)
        try:
            n = int(self.headers.get("Content-Length", 0))
            d = json.loads(self.rfile.read(n) or b"{}")
            r = {"ok": True}
            if u.path == "/api/rotate":
                LIB.rotate(d["path"], 90 if int(d.get("deg", 90)) > 0 else -90)
            elif u.path == "/api/delete":
                LIB.delete(d["paths"], bool(d.get("permanent")))
            elif u.path == "/api/move":
                LIB.move(d["paths"], d.get("album", ""))
            elif u.path == "/api/album/create":
                r["path"] = LIB.create_album(d["name"], d.get("parent", ""))
            elif u.path == "/api/album/rename":
                r["path"] = LIB.rename_album(d["path"], d["name"])
            elif u.path == "/api/album/delete":
                LIB.delete_album(d["path"])
            elif u.path == "/api/trash/restore":
                LIB.restore(set(d["ids"]))
            elif u.path == "/api/trash/empty":
                LIB.empty_trash(set(d["ids"]) if d.get("ids") else None)
            else:
                return self.send(404, {"error": "Bulunamadı"})
            r["version"] = LIB.index["version"]
            self.send(200, r)
        except ValueError as e:
            self.send(400, {"error": str(e)})
        except Exception as e:
            self.send(500, {"error": str(e)})


def udp_discovery():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        s.bind(("", UDP_PORT))
    except OSError as e:
        print("Otomatik bulma devre dışı:", e)
        return
    while True:
        try:
            data, addr = s.recvfrom(256)
            if data.strip() == b"FOTOAYNA?":
                s.sendto(f"FOTOAYNA:{HTTP_PORT}:{socket.gethostname()}".encode(), addr)
        except Exception:
            time.sleep(1)


def main():
    global LIB
    cfg = load_config()
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    root = args[0] if args else cfg.get("root")
    if "--klasor-sec" in sys.argv or not root or not os.path.isdir(root):
        root = choose_folder()
        if not root or not os.path.isdir(root):
            print("Klasör seçilmedi. Çıkılıyor.")
            time.sleep(3)
            return
    cfg["root"] = root
    save_config(cfg)

    print("=" * 56)
    print(f"  {APP} çalışıyor")
    print(f"  Klasör : {root}")
    print("  Taranıyor...")
    LIB = Library(root)
    print(f"  Fotoğraf: {LIB.album_list()['total']}  (HEIC desteği: {'var' if HEIC else 'yok'})")
    for ip in local_ips():
        print(f"  Projektörde bu adresi gir: {ip}")
    print(f"  PC'de aç : http://localhost:{HTTP_PORT}")
    print("  Kapatmak için bu pencereyi kapat.")
    print("  (Klasörü değiştirmek için: FotoAyna.exe --klasor-sec)")
    print("=" * 56)

    threading.Thread(target=udp_discovery, daemon=True).start()
    srv = ThreadingHTTPServer(("0.0.0.0", HTTP_PORT), Handler)
    if "--tarayici-acma" not in sys.argv:
        threading.Timer(1.0, lambda: webbrowser.open(f"http://localhost:{HTTP_PORT}")).start()
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
