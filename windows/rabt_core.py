"""Rabt host core: HTTP API + LAN discovery. Python standard library only.

Protocol v1 (see ../PROTOCOL.md). The phone is always the client, so the laptop
never needs to reach the phone. An internet mode later only has to change how the
client finds a base URL (relay or tunnel); the API stays the same.
"""
import sys, json, os, secrets, socket, threading, time, mimetypes, re, hmac
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs, unquote

APP = "rabt"
PROTO = 1
HTTP_PORT = 45455
DISCO_PORT = 45454
RC_PORT = 45456   # UDP, fast path for mouse moves and scrolling
MEDIA_EXT = {".mp4", ".mkv", ".webm", ".avi", ".mov", ".m4v", ".3gp",
             ".mp3", ".m4a", ".aac", ".flac", ".wav", ".ogg", ".opus"}


def config_dir():
    base = os.environ.get("APPDATA") or os.path.join(os.path.expanduser("~"), ".config")
    d = os.path.join(base, "Rabt")
    os.makedirs(d, exist_ok=True)
    return d


class State:
    """All mutable host state. Thread safe. Persists to a JSON file."""

    def __init__(self, path=None, name=None):
        self.path = path or os.path.join(config_dir(), "state.json")
        self.lock = threading.RLock()
        self.cond = threading.Condition(self.lock)
        self.name = name or socket.gethostname()
        self.tokens = {}          # token -> {"name":..., "added":...}
        self.roots = []           # [{"name":..., "path":...}]
        self.allow_rc = True
        self.allow_upload = True
        self.transfer = None
        self.full_access = False  # opt-in: whole laptop instead of chosen folders
        self.history = []         # recent clipboard entries for the UI
        self.items = {}           # id -> item
        self.rev = 0
        self.clip = {"seq": 0, "text": "", "ts": 0, "from": ""}
        self.pair_code = None
        self.pair_expires = 0
        self.pair_fails = 0
        self.on_event = lambda kind, data: None
        self.set_host_clipboard = lambda text: None
        self.rc = None
        self.load()

    # ---- persistence
    def load(self):
        try:
            with open(self.path, "r", encoding="utf-8") as f:
                d = json.load(f)
        except Exception:
            return
        self.name = d.get("name", self.name)
        self.tokens = d.get("tokens", {})
        self.roots = d.get("roots", [])
        self.allow_rc = d.get("allow_rc", True)
        self.allow_upload = d.get("allow_upload", True)
        self.full_access = d.get("full_access", False)
        self.items = {i["id"]: i for i in d.get("items", [])}
        self.rev = d.get("rev", 0)

    def save(self):
        with self.lock:
            d = {"name": self.name, "tokens": self.tokens, "roots": self.roots,
                 "allow_rc": self.allow_rc, "allow_upload": self.allow_upload, "full_access": self.full_access,
                 "items": list(self.items.values()), "rev": self.rev}
            tmp = self.path + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(d, f, ensure_ascii=False)
            os.replace(tmp, self.path)

    # ---- pairing
    def new_pair_code(self):
        with self.lock:
            self.pair_code = "%06d" % secrets.randbelow(1000000)
            self.pair_expires = time.time() + 300
            self.pair_fails = 0
            return self.pair_code

    def try_pair(self, code, dev_name):
        with self.lock:
            if not self.pair_code or time.time() > self.pair_expires:
                return None
            if self.pair_fails >= 5:
                self.pair_code = None
                return None
            if not hmac.compare_digest(str(code), self.pair_code):
                self.pair_fails += 1
                return None
            token = secrets.token_urlsafe(32)
            self.tokens[token] = {"name": (dev_name or "phone")[:40], "added": int(time.time())}
            self.pair_code = None
            self.save()
        self.on_event("paired", dev_name)
        return token

    def valid(self, token):
        with self.lock:
            return token in self.tokens

    def revoke(self, token):
        with self.lock:
            self.tokens.pop(token, None)
            self.save()

    # ---- clipboard
    def clip_from_host(self, text):
        self._set_clip(text, "laptop")

    def clip_from_phone(self, text):
        self._set_clip(text, "phone")
        self.set_host_clipboard(text)

    def _set_clip(self, text, who):
        with self.cond:
            if text == self.clip["text"] and who == self.clip["from"]:
                return self.clip["seq"]
            self.clip = {"seq": self.clip["seq"] + 1, "text": text[:200000],
                         "ts": int(time.time() * 1000), "from": who}
            self.history = ([dict(self.clip)] + self.history)[:30]
            self.cond.notify_all()
            return self.clip["seq"]

    def wait_clip(self, since, wait):
        end = time.time() + wait
        with self.cond:
            while self.clip["seq"] <= since:
                left = end - time.time()
                if left <= 0:
                    break
                self.cond.wait(left)
            return dict(self.clip)

    # ---- notes and tasks (last write wins by client "updated" ms)
    def merge_items(self, incoming):
        n = 0
        with self.cond:
            for it in incoming:
                if not isinstance(it, dict) or not it.get("id"):
                    continue
                it = {"id": str(it["id"])[:64], "kind": "task" if it.get("kind") == "task" else "note",
                      "title": str(it.get("title", ""))[:500], "body": str(it.get("body", ""))[:200000],
                      "done": bool(it.get("done", False)), "deleted": bool(it.get("deleted", False)),
                      "updated": int(it.get("updated", 0))}
                old = self.items.get(it["id"])
                if old and old["updated"] >= it["updated"]:
                    continue
                self.rev += 1
                it["rev"] = self.rev
                self.items[it["id"]] = it
                n += 1
            if n:
                self.save()
                self.cond.notify_all()
            return n

    def items_since(self, since, wait=0):
        end = time.time() + wait
        with self.cond:
            while self.rev <= since and wait > 0:
                left = end - time.time()
                if left <= 0:
                    break
                self.cond.wait(left)
            return self.rev, [i for i in self.items.values() if i["rev"] > since]

    # ---- files
    def all_roots(self):
        """Chosen folders, plus every drive when full access is switched on."""
        with self.lock:
            roots = list(self.roots)
            full = self.full_access
        if full:
            names = {r["name"] for r in roots}
            for r in system_roots():
                if r["name"] not in names:
                    roots.append(r)
        return roots

    def resolve(self, vpath):
        """Virtual path 'RootName/sub/dir' -> real path inside a shared root, or None."""
        vpath = (vpath or "").replace("\\", "/").strip("/")
        if not vpath:
            return None
        parts = vpath.split("/")
        root = next((r for r in self.all_roots() if r["name"] == parts[0]), None)
        if not root:
            return None
        base = os.path.realpath(root["path"])
        real = os.path.realpath(os.path.join(base, *parts[1:]))
        if real != base and not real.startswith(base if base.endswith(os.sep) else base + os.sep):
            return None
        return real

    def list_dir(self, vpath):
        if not vpath.strip("/"):
            return [{"name": r["name"], "dir": True, "size": 0, "mtime": 0} for r in self.all_roots()]
        real = self.resolve(vpath)
        if not real or not os.path.isdir(real):
            return None
        out = []
        try:
            for e in os.scandir(real):
                if e.name.startswith("."):
                    continue
                try:
                    st = e.stat()
                    out.append({"name": e.name, "dir": e.is_dir(), "size": 0 if e.is_dir() else st.st_size,
                                "mtime": int(st.st_mtime)})
                except OSError:
                    pass
        except OSError:
            return None
        out.sort(key=lambda x: (not x["dir"], x["name"].lower()))
        return out

    def media(self, q="", limit=1500):
        q = q.lower()
        out = []
        roots = list(self.roots)
        if self.full_access:
            home = os.path.expanduser("~")
            for n in ("Videos", "Music", "Downloads", "Desktop"):
                p = os.path.join(home, n)
                if os.path.isdir(p):
                    roots.append({"name": "Home-" + n, "path": p})
        for r in roots:
            base = os.path.realpath(r["path"])
            for dp, dns, fns in os.walk(base):
                dns[:] = [d for d in dns if not d.startswith(".")]
                for fn in fns:
                    if os.path.splitext(fn)[1].lower() in MEDIA_EXT and q in fn.lower():
                        rel = os.path.relpath(os.path.join(dp, fn), base).replace(os.sep, "/")
                        try:
                            size = os.path.getsize(os.path.join(dp, fn))
                        except OSError:
                            continue
                        out.append({"name": fn, "path": r["name"] + "/" + rel, "size": size,
                                    "audio": os.path.splitext(fn)[1].lower() in {".mp3", ".m4a", ".aac", ".flac", ".wav", ".ogg", ".opus"}})
                        if len(out) >= limit:
                            return out
        return out


def make_handler(state):
    class H(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        disable_nagle_algorithm = True   # without this, keep-alive requests stall ~40 ms each (found by profiling)
        wbufsize = 65536                 # send headers and body together
        server_version = "Rabt/1"

        def log_message(self, *a):
            pass

        # -- helpers
        def _json(self, obj, code=200):
            b = json.dumps(obj, ensure_ascii=False).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(b)))
            self.end_headers()
            self.wfile.write(b)

        def _err(self, code, msg):
            self._json({"error": msg}, code)

        def _body(self, limit=5 * 1024 * 1024):
            n = int(self.headers.get("Content-Length") or 0)
            if n > limit:
                raise ValueError("too large")
            return self.rfile.read(n) if n else b""

        def _auth(self, q):
            h = self.headers.get("Authorization", "")
            t = h[7:] if h.startswith("Bearer ") else (q.get("t", [""])[0])
            return state.valid(t)

        def do_GET(self):
            self._route("GET")

        def do_POST(self):
            self._route("POST")

        def _route(self, method):
            u = urlparse(self.path)
            q = parse_qs(u.query)
            p = u.path
            try:
                if p == "/api/ping" and method == "GET":
                    return self._json({"app": APP, "v": PROTO, "name": state.name})
                if p == "/api/pair" and method == "POST":
                    d = json.loads(self._body() or b"{}")
                    tok = state.try_pair(d.get("code", ""), d.get("name", ""))
                    if not tok:
                        return self._err(403, "bad or expired code")
                    return self._json({"token": tok, "host_name": state.name})
                if not self._auth(q):
                    return self._err(401, "not paired")
                g = lambda k, dflt="": q.get(k, [dflt])[0]
                if p == "/api/clip":
                    if method == "GET":
                        return self._json(state.wait_clip(int(g("since", "0")), min(int(g("wait", "0")), 30)))
                    d = json.loads(self._body())
                    return self._json({"seq": (state.clip_from_phone(str(d.get("text", ""))) or state.clip["seq"])})
                if p == "/api/sync":
                    if method == "GET":
                        rev, items = state.items_since(int(g("since", "0")), min(int(g("wait", "0")), 30))
                        return self._json({"rev": rev, "items": items})
                    d = json.loads(self._body())
                    state.merge_items(d.get("items", []))
                    return self._json({"rev": state.rev})
                if p == "/api/fs/roots":
                    return self._json({"roots": state.list_dir(""), "full": state.full_access})
                if p == "/api/fs/list":
                    r = state.list_dir(g("path"))
                    return self._json({"entries": r}) if r is not None else self._err(404, "not found")
                if p == "/api/fs/get":
                    return self._send_file(state.resolve(g("path")))
                if p == "/api/fs/put" and method == "POST":
                    return self._upload(g("path"), g("name"))
                if p == "/api/media":
                    return self._json({"items": state.media(g("q"))})
                if p == "/api/rc" and method == "POST":
                    if not state.allow_rc or state.rc is None:
                        return self._err(403, "remote control is off")
                    d = json.loads(self._body())
                    state.rc.handle(d)
                    return self._json({"ok": True})
                return self._err(404, "no such endpoint")
            except (BrokenPipeError, ConnectionResetError):
                pass
            except ValueError as e:
                self._err(400, str(e))
            except Exception as e:  # keep the server alive
                try:
                    self._err(500, type(e).__name__)
                except Exception:
                    pass

        def _send_file(self, real):
            if not real or not os.path.isfile(real):
                return self._err(404, "not found")
            size = os.path.getsize(real)
            start, end = 0, size - 1
            rng = self.headers.get("Range")
            code = 200
            if rng:
                m = re.match(r"bytes=(\d*)-(\d*)", rng)
                if m:
                    if m.group(1) == "" and m.group(2):
                        start = max(0, size - int(m.group(2)))
                    else:
                        start = int(m.group(1) or 0)
                        if m.group(2):
                            end = min(int(m.group(2)), size - 1)
                    if start >= size:
                        self.send_response(416)
                        self.send_header("Content-Range", "bytes */%d" % size)
                        self.send_header("Content-Length", "0")
                        self.end_headers()
                        return
                    code = 206
            ctype = mimetypes.guess_type(real)[0] or "application/octet-stream"
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(end - start + 1))
            if code == 206:
                self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, size))
            fn = os.path.basename(real).encode("utf-8", "ignore").decode("latin-1", "ignore")
            self.send_header("Content-Disposition", 'inline; filename="%s"' % fn.replace('"', ""))
            self.end_headers()
            with open(real, "rb") as f:
                f.seek(start)
                left = end - start + 1
                while left > 0:
                    chunk = f.read(min(262144, left))
                    if not chunk:
                        break
                    self.wfile.write(chunk)
                    left -= len(chunk)

        def _upload(self, vdir, name):
            if not state.allow_upload:
                return self._err(403, "uploads are off")
            name = os.path.basename(unquote(name).replace("\\", "/"))
            if not name or name.startswith("."):
                return self._err(400, "bad name")
            d = state.resolve(vdir)
            if not d or not os.path.isdir(d):
                return self._err(404, "folder not found")
            dest = os.path.join(d, name)
            base, ext = os.path.splitext(dest)
            i = 1
            while os.path.exists(dest):
                dest = "%s (%d)%s" % (base, i, ext)
                i += 1
            n = int(self.headers.get("Content-Length") or 0)
            tmp = dest + ".rabt-part"
            xf = {"name": os.path.basename(dest), "done": 0, "total": n, "t0": time.time(), "dir": "in"}
            state.transfer = xf
            with open(tmp, "wb") as f:
                left = n
                while left > 0:
                    chunk = self.rfile.read(min(262144, left))
                    if not chunk:
                        break
                    f.write(chunk)
                    left -= len(chunk)
                    xf["done"] = n - left
            if state.transfer is xf:
                state.transfer = None
            if left:
                os.remove(tmp)
                return self._err(400, "incomplete upload")
            os.replace(tmp, dest)
            state.on_event("upload", os.path.basename(dest))
            self._json({"ok": True, "name": os.path.basename(dest)})

    return H


def system_roots():
    if sys.platform.startswith("win"):
        import ctypes
        mask = ctypes.windll.kernel32.GetLogicalDrives()
        return [{"name": "%s:" % chr(65 + i), "path": "%s:\\" % chr(65 + i)} for i in range(26) if mask >> i & 1]
    return [{"name": "Computer", "path": "/"}]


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
        for i in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ips.add(i[4][0])
    except Exception:
        pass
    return sorted(i for i in ips if not i.startswith("127."))


class ExclusiveServer(ThreadingHTTPServer):
    """Refuses to share a port. On Windows, SO_REUSEADDR lets a second copy bind the same port and
    then connections go to either copy at random, so use SO_EXCLUSIVEADDRUSE there."""
    allow_reuse_address = not sys.platform.startswith("win")
    daemon_threads = True

    def server_bind(self):
        if sys.platform.startswith("win"):
            self.socket.setsockopt(socket.SOL_SOCKET, getattr(socket, "SO_EXCLUSIVEADDRUSE", -5), 1)
        super().server_bind()


class Host:
    def __init__(self, state, port=HTTP_PORT, disco_port=DISCO_PORT, rc_port=RC_PORT):
        self.state, self.port, self.disco_port, self.rc_port = state, port, disco_port, rc_port
        self.httpd = None
        self._udp = None
        self._stop = False

    def start(self):
        self.httpd = ExclusiveServer(("0.0.0.0", self.port), make_handler(self.state))
        self.httpd.daemon_threads = True
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        threading.Thread(target=self._disco, daemon=True).start()
        threading.Thread(target=self._rc_udp, daemon=True).start()

    def _disco(self):
        try:
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            s.bind(("", self.disco_port))
            s.settimeout(1.0)
            self._udp = s
        except OSError:
            return
        while not self._stop:
            try:
                data, addr = s.recvfrom(256)
            except socket.timeout:
                continue
            except OSError:
                break
            if data.strip() == b"RABT?":
                reply = json.dumps({"app": APP, "v": PROTO, "name": self.state.name, "port": self.port}).encode()
                try:
                    s.sendto(reply, addr)
                except OSError:
                    pass

    def _rc_udp(self):
        """Fast path: 'token|m|dx|dy' (move) and 'token|s|dy' (scroll) datagrams. Loss tolerant."""
        try:
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            s.bind(("", self.rc_port))
            s.settimeout(1.0)
            self._rc = s
        except OSError:
            return
        st = self.state
        while not self._stop:
            try:
                data, _ = s.recvfrom(256)
            except socket.timeout:
                continue
            except OSError:
                break
            try:
                p = data.decode("ascii", "ignore").split("|")
                if len(p) < 3 or not st.valid(p[0]) or not st.allow_rc or st.rc is None:
                    continue
                if p[1] == "m" and len(p) == 4:
                    st.rc.handle({"action": "move", "dx": int(p[2]), "dy": int(p[3])})
                elif p[1] == "s":
                    st.rc.handle({"action": "scroll", "dy": int(p[2])})
            except Exception:
                pass

    def stop(self):
        self._stop = True
        if self.httpd:
            self.httpd.shutdown()
            self.httpd.server_close()
        if self._udp:
            self._udp.close()
        if getattr(self, "_rc", None):
            self._rc.close()
