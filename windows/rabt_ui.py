"""Rabt desktop UI server. Serves the HTML interface on 127.0.0.1 only and opens it in a
chromeless Edge/Chrome app window. Python standard library only."""
import os, sys, json, time, tempfile, uuid, hmac, hashlib, secrets, subprocess, threading, shutil, webbrowser, collections
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse
import rabt_core as core

UI_PORT = 45457
HERE = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))


# ---------------------------------------------------------------- host clipboard
class HostClipboard:
    """Read/write the laptop clipboard without tkinter (ctypes on Windows; xclip/wl-clipboard elsewhere)."""
    def __init__(self):
        self.win = sys.platform.startswith("win")
        if self.win:
            import ctypes
            from ctypes import c_void_p, c_uint, c_size_t
            self.ct = ctypes
            u, k = ctypes.windll.user32, ctypes.windll.kernel32
            u.OpenClipboard.argtypes = [c_void_p]; u.GetClipboardData.argtypes = [c_uint]; u.GetClipboardData.restype = c_void_p
            u.SetClipboardData.argtypes = [c_uint, c_void_p]; u.SetClipboardData.restype = c_void_p
            k.GlobalAlloc.argtypes = [c_uint, c_size_t]; k.GlobalAlloc.restype = c_void_p
            k.GlobalLock.argtypes = [c_void_p]; k.GlobalLock.restype = c_void_p; k.GlobalUnlock.argtypes = [c_void_p]
            self.u, self.k = u, k

    def _open(self):
        for _ in range(10):
            if self.u.OpenClipboard(None):
                return True
            time.sleep(0.02)
        return False

    def get(self):
        if self.win:
            if not self._open():
                return None
            try:
                h = self.u.GetClipboardData(13)
                if not h:
                    return ""
                p = self.k.GlobalLock(h)
                try:
                    return self.ct.wstring_at(p)
                finally:
                    self.k.GlobalUnlock(h)
            finally:
                self.u.CloseClipboard()
        for cmd in (["wl-paste", "-n"], ["xclip", "-o", "-selection", "clipboard"], ["xsel", "-ob"]):
            if shutil.which(cmd[0]):
                try:
                    return subprocess.run(cmd, capture_output=True, timeout=2).stdout.decode("utf-8", "replace")
                except Exception:
                    return None
        return None

    def set(self, text):
        if self.win:
            data = (text + "\0").encode("utf-16-le")
            h = self.k.GlobalAlloc(0x2002, len(data))
            p = self.k.GlobalLock(h)
            self.ct.memmove(p, data, len(data))
            self.k.GlobalUnlock(h)
            if self._open():
                try:
                    self.u.EmptyClipboard()
                    self.u.SetClipboardData(13, h)
                finally:
                    self.u.CloseClipboard()
            return
        for cmd in (["wl-copy"], ["xclip", "-selection", "clipboard"], ["xsel", "-ib"]):
            if shutil.which(cmd[0]):
                try:
                    subprocess.run(cmd, input=text.encode(), timeout=2)
                except Exception:
                    pass
                return


# ---------------------------------------------------------------- folder picker
def pick_folder():
    """Native folder dialog in a child process (tkinter ships with python.org Python)."""
    if sys.platform.startswith("win"):
        ps = ("Add-Type -AssemblyName System.Windows.Forms; $f=New-Object System.Windows.Forms.Form; $f.TopMost=$true; "
              "$d=New-Object System.Windows.Forms.FolderBrowserDialog; $d.Description='Choose a folder to share with your phone'; "
              "if($d.ShowDialog($f) -eq 'OK'){[Console]::OutputEncoding=[Text.Encoding]::UTF8; $d.SelectedPath}")
        try:
            r = subprocess.run(["powershell", "-NoProfile", "-STA", "-WindowStyle", "Hidden", "-Command", ps], capture_output=True, timeout=300,
                               creationflags=0x08000000)
            return r.stdout.decode("utf-8", "replace").strip()
        except Exception:
            return ""
    if getattr(sys, "frozen", False):
        return ""
    code = ("import tkinter as tk\nfrom tkinter import filedialog\nr=tk.Tk();r.withdraw();r.attributes('-topmost',True)\n"
            "print(filedialog.askdirectory(title='Choose a folder to share with your phone'))")
    try:
        out = subprocess.run([sys.executable, "-c", code], capture_output=True, timeout=300).stdout.decode("utf-8", "replace").strip()
        return out
    except Exception:
        return ""


def stamp(old=None):
    """Millisecond timestamp that is always newer than the item's previous one."""
    return max(int(time.time() * 1000), (old["updated"] + 1) if old else 0)


def tid(token):
    return hashlib.sha256(token.encode()).hexdigest()[:12]


# ---------------------------------------------------------------- server
class Ui:
    def __init__(self, state, port=UI_PORT):
        self.state = state
        self.key = secrets.token_urlsafe(24)
        self.events = collections.deque(maxlen=40)
        self.ev_id = 0
        self.last_ping = 0.0
        self.pinged = False
        self.started = time.time()
        self.quit_cb = lambda: None
        self.clip = HostClipboard()
        self.last_host_clip = None
        self.keep_bg = False
        self.httpd = None
        self.port = port
        self.index_path = os.path.join(HERE, "ui", "index.html")
        prev = state.on_event
        def on_event(kind, data):
            prev(kind, data)
            self.ev_id += 1
            self.events.append({"id": self.ev_id, "kind": kind, "data": str(data)})
        state.on_event = on_event
        state.set_host_clipboard = self._set_host_clip

    # -- clipboard
    def _set_host_clip(self, text):
        self.last_host_clip = text
        try:
            self.clip.set(text)
        except Exception:
            pass

    def _clip_loop(self):
        while True:
            time.sleep(0.5)
            try:
                cur = self.clip.get()
            except Exception:
                cur = None
            if cur and cur != self.last_host_clip:
                self.last_host_clip = cur
                self.state.clip_from_host(cur)

    # -- snapshot for the page
    def snapshot(self):
        s = self.state
        with s.lock:
            code = s.pair_code if (s.pair_code and time.time() < s.pair_expires) else None
            return {
                "name": s.name, "ips": core.local_ips(), "port": core.HTTP_PORT,
                "code": code, "code_left": max(0, int(s.pair_expires - time.time())) if code else 0,
                "phones": [{"id": tid(t), "name": v["name"], "added": v.get("added", 0)} for t, v in s.tokens.items()],
                "roots": list(s.roots), "full": s.full_access, "rc": s.allow_rc, "upload": s.allow_upload,
                "bg": self.keep_bg,
                "items": sorted([i for i in s.items.values() if not i["deleted"]], key=lambda i: -i["updated"]),
                "clip": dict(s.clip), "history": list(s.history),
                "transfer": dict(s.transfer) if s.transfer else None,
                "events": list(self.events), "now": time.time(),
            }

    def act(self, d):
        s = self.state
        op = d.get("op")
        if op == "new_code":
            s.new_pair_code()
        elif op == "revoke":
            for t in list(s.tokens):
                if tid(t) == d.get("id"):
                    s.revoke(t)
        elif op == "set":
            k = d.get("key"); v = bool(d.get("value"))
            if k == "full": s.full_access = v
            elif k == "rc": s.allow_rc = v
            elif k == "upload": s.allow_upload = v
            elif k == "bg": self.keep_bg = v
            s.save()
        elif op == "add_root":
            p = d.get("path") or pick_folder()
            if not p or not os.path.isdir(p):
                return {"ok": False, "error": "No folder chosen" if not p else "That folder does not exist"}
            name = os.path.basename(p.rstrip("/\\")) or p.replace(":", "").replace("\\", "")
            names = {r["name"] for r in s.roots}
            base, i = name, 2
            while name in names:
                name = "%s %d" % (base, i); i += 1
            s.roots.append({"name": name, "path": os.path.normpath(p)}); s.save()
        elif op == "del_root":
            i = int(d.get("index", -1))
            if 0 <= i < len(s.roots):
                del s.roots[i]; s.save()
        elif op == "save_item":
            t = str(d.get("title", "")).strip()
            if not t:
                return {"ok": False, "error": "Give it a title"}
            iid = d.get("id") or uuid.uuid4().hex
            old = s.items.get(iid)
            s.merge_items([{"id": iid, "kind": d.get("kind", "note"), "title": t, "body": str(d.get("body", "")),
                            "done": bool(old and old["done"]), "updated": stamp(old)}])
            return {"ok": True, "id": iid}
        elif op == "toggle_done":
            it = s.items.get(d.get("id"))
            if it: s.merge_items([dict(it, done=not it["done"], updated=stamp(it))])
        elif op == "delete_item":
            it = s.items.get(d.get("id"))
            if it: s.merge_items([dict(it, deleted=True, updated=stamp(it))])
        elif op == "send_phone":
            t = str(d.get("text", "")).strip()
            if t:
                self.last_host_clip = t
                s.clip_from_host(t); self._set_host_clip(t)
        elif op == "copy_local":
            self._set_host_clip(str(d.get("text", "")))
        elif op == "quit":
            threading.Thread(target=self.quit_cb, daemon=True).start()
        return {"ok": True}

    # -- http
    def handler(self):
        ui = self

        class H(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"
            disable_nagle_algorithm = True
            def log_message(self, *a): pass

            def _ok_host(self):
                return self.headers.get("Host", "") in ("127.0.0.1:%d" % ui.port, "localhost:%d" % ui.port)

            def _authed(self):
                ck = self.headers.get("Cookie", "")
                for part in ck.split(";"):
                    k, _, v = part.strip().partition("=")
                    if k == "rabt_ui" and hmac.compare_digest(v, ui.key):
                        return True
                return False

            def _send(self, code, body, ctype="application/json", extra=None):
                if isinstance(body, (dict, list)):
                    body = json.dumps(body, ensure_ascii=False)
                b = body.encode("utf-8") if isinstance(body, str) else body
                self.send_response(code)
                self.send_header("Content-Type", ctype + ("; charset=utf-8" if ctype.startswith("text") or "json" in ctype else ""))
                self.send_header("Content-Length", str(len(b)))
                self.send_header("Cache-Control", "no-store")
                for k, v in (extra or {}).items():
                    self.send_header(k, v)
                self.end_headers()
                self.wfile.write(b)

            def do_GET(self):
                if not self._ok_host():
                    return self._send(403, {"error": "bad host"})
                u = urlparse(self.path)
                if u.path == "/":
                    q = dict(x.split("=", 1) for x in u.query.split("&") if "=" in x)
                    if hmac.compare_digest(q.get("k", ""), ui.key):
                        return self._send(302, b"", "text/plain", {"Location": "/", "Set-Cookie": "rabt_ui=%s; Path=/; HttpOnly; SameSite=Lax" % ui.key})
                    if self._authed():
                        try:
                            with open(ui.index_path, "rb") as f:
                                return self._send(200, f.read(), "text/html")
                        except OSError as e:
                            return self._send(500, "Rabt could not find its interface files (%s)." % e, "text/plain")
                    return self._send(403, "<html><body style='font:16px sans-serif;background:#1e1628;color:#f6ece2;display:grid;place-items:center;height:100vh'>"
                                           "<div>This Rabt window is out of date.<br>Close it and start Rabt again.</div></body></html>", "text/html")
                if not self._authed():
                    return self._send(403, {"error": "not allowed"})
                if u.path == "/api/state":
                    ui.last_ping = time.time(); ui.pinged = True
                    return self._send(200, ui.snapshot())
                self._send(404, {"error": "not found"})

            def do_POST(self):
                if not self._ok_host() or not self._authed():
                    return self._send(403, {"error": "not allowed"})
                org = self.headers.get("Origin")
                if org and org not in ("http://127.0.0.1:%d" % ui.port, "http://localhost:%d" % ui.port):
                    return self._send(403, {"error": "bad origin"})
                n = int(self.headers.get("Content-Length") or 0)
                try:
                    d = json.loads(self.rfile.read(n) or b"{}")
                except Exception:
                    return self._send(400, {"error": "bad json"})
                if urlparse(self.path).path == "/api/act":
                    return self._send(200, ui.act(d))
                self._send(404, {"error": "not found"})
        return H

    def start(self):
        last = None
        for p in ([self.port] if self.port == 0 else range(self.port, self.port + 10)):
            try:
                self.httpd = core.ExclusiveServer(("127.0.0.1", p), self.handler())
                break
            except OSError as e:
                last = e
        else:
            raise last
        self.port = self.httpd.server_address[1]
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        threading.Thread(target=self._clip_loop, daemon=True).start()
        threading.Thread(target=self._watch, daemon=True).start()
        with open(os.path.join(core.config_dir(), "ui.json"), "w") as f:
            json.dump({"port": self.port, "key": self.key, "pid": os.getpid()}, f)

    def _watch(self):
        """No window for a while and background mode is off -> quit."""
        while True:
            time.sleep(2)
            if self.keep_bg:
                continue
            idle = time.time() - (self.last_ping if self.pinged else self.started)
            if idle > (10 if self.pinged else 60):
                self.quit_cb(); return

    def url(self):
        return "http://127.0.0.1:%d/?k=%s" % (self.port, self.key)


# ---------------------------------------------------------------- opening the window
def find_browser():
    cands = []
    if sys.platform.startswith("win"):
        for env in ("PROGRAMFILES(X86)", "PROGRAMFILES", "LOCALAPPDATA"):
            b = os.environ.get(env)
            if b:
                cands.append(os.path.join(b, "Microsoft", "Edge", "Application", "msedge.exe"))
        try:
            import winreg
            for exe in ("msedge.exe", "chrome.exe"):
                for hive in (winreg.HKEY_LOCAL_MACHINE, winreg.HKEY_CURRENT_USER):
                    try:
                        with winreg.OpenKey(hive, "SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\App Paths\\" + exe) as k:
                            cands.append(winreg.QueryValue(k, None))
                    except OSError:
                        pass
                if exe == "msedge.exe":
                    cands.append(shutil.which("msedge") or "")
        except Exception:
            pass
        for env in ("PROGRAMFILES(X86)", "PROGRAMFILES", "LOCALAPPDATA"):
            b = os.environ.get(env)
            if b:
                cands.append(os.path.join(b, "Google", "Chrome", "Application", "chrome.exe"))
        cands.append(shutil.which("chrome") or "")
    else:
        cands += [shutil.which(n) or "" for n in ("microsoft-edge", "google-chrome", "chromium", "chromium-browser")]
    return next((c.strip('"') for c in cands if c and os.path.exists(c.strip('"'))), None)


def message_box(title, text):
    if sys.platform.startswith("win"):
        try:
            import ctypes
            ctypes.windll.user32.MessageBoxW(None, text, title, 0x10)
            return
        except Exception:
            pass
    print(title + ": " + text)


def open_window(url):
    """Open Rabt as a chromeless app window. Never opens a normal browser tab.
    Returns False (after telling the user) if Edge/Chrome is missing or cannot start."""
    exe = find_browser()
    if not exe:
        message_box("Rabt", "Rabt needs Microsoft Edge or Google Chrome to show its window, and neither was found.\n\n"
                            "Edge comes with Windows 10 and 11. Install Edge or Chrome, then start Rabt again.")
        return False
    prof = tempfile.mkdtemp(prefix="rabt-ui-")   # fresh profile each run: no restored old windows or stale cookies
    try:
        subprocess.Popen([exe, "--app=" + url, "--user-data-dir=" + prof, "--window-size=1040,720",
                          "--no-first-run", "--no-default-browser-check", "--disable-sync", "--disable-extensions",
                          "--disable-features=Translate,msEdgeSyncConsent,msImplicitSignin,msEdgeSigninConsent,msEdgeOnRamp"])
        return True
    except Exception as e:
        message_box("Rabt", "Rabt could not open its window (%s)." % e)
        return False
