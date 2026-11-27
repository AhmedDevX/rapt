"""Headless end-to-end test of the Rabt host API. Run: python tests/test_core.py"""
import os, sys, json, tempfile, time, threading, socket, urllib.request, urllib.error
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "windows"))
import rabt_core as core
from rabt_rc import RemoteControl

tmp = tempfile.mkdtemp()
share = os.path.join(tmp, "Docs"); os.makedirs(os.path.join(share, "sub"))
open(os.path.join(share, "a.txt"), "w").write("hello rabt")
open(os.path.join(share, "sub", "clip.mp4"), "wb").write(bytes(range(256)) * 40)
secret = os.path.join(tmp, "secret.txt"); open(secret, "w").write("nope")
st = core.State(path=os.path.join(tmp, "s.json"), name="TestPC")
st.roots = [{"name": "Docs", "path": share}]
st.rc = RemoteControl()
pasted = []; st.set_host_clipboard = pasted.append
host = core.Host(st, port=45999, disco_port=45998, rc_port=45997); host.start()
B = "http://127.0.0.1:45999"

def call(path, body=None, tok=None, method=None, headers=None, raw=None):
    h = dict(headers or {})
    if tok: h["Authorization"] = "Bearer " + tok
    data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
    r = urllib.request.Request(B + path, data=data, headers=h, method=method or ("POST" if data is not None else "GET"))
    try:
        with urllib.request.urlopen(r, timeout=10) as x:
            return x.status, x.read(), dict(x.headers)
    except urllib.error.HTTPError as e:
        return e.code, e.read(), {}

def J(t): return json.loads(t[1])
ok = lambda c, m: (print(("PASS " if c else "FAIL ") + m), None if c else sys.exit(1))

ok(J(call("/api/ping"))["app"] == "rabt", "ping")
ok(call("/api/clip")[0] == 401, "unauth rejected")
code = st.new_pair_code()
ok(call("/api/pair", {"code": "000000" if code != "000000" else "111111", "name": "x"})[0] == 403, "wrong code rejected")
tok = J(call("/api/pair", {"code": code, "name": "Pixel"}))["token"]
ok(bool(tok), "pair ok")
ok(call("/api/pair", {"code": code, "name": "again"})[0] == 403, "code single use")
# clipboard
call("/api/clip", {"text": "from phone"}, tok); ok(pasted == ["from phone"], "phone->laptop clipboard")
st.clip_from_host("from laptop")
c = J(call("/api/clip?since=0", tok=tok)); ok(c["text"] == "from laptop" and c["seq"] == 2, "laptop->phone clipboard")
t0 = time.time(); threading.Timer(0.5, st.clip_from_host, ["late"]).start()
c = J(call("/api/clip?since=2&wait=5", tok=tok)); ok(c["text"] == "late" and time.time() - t0 < 3, "clipboard long poll wakes")
# sync
call("/api/sync", {"items": [{"id": "n1", "kind": "note", "title": "A", "body": "b", "updated": 100}]}, tok)
call("/api/sync", {"items": [{"id": "n1", "kind": "note", "title": "OLD", "body": "b", "updated": 50}]}, tok)
r = J(call("/api/sync?since=0", tok=tok)); ok(r["items"][0]["title"] == "A", "LWW keeps newer")
call("/api/sync", {"items": [{"id": "t1", "kind": "task", "title": "T", "done": True, "updated": 200}]}, tok)
r2 = J(call("/api/sync?since=%d" % r["rev"], tok=tok)); ok([i["id"] for i in r2["items"]] == ["t1"], "incremental sync")
call("/api/sync", {"items": [{"id": "n1", "kind": "note", "title": "A", "deleted": True, "updated": 300}]}, tok)
r3 = J(call("/api/sync?since=%d" % r2["rev"], tok=tok)); ok(r3["items"][0]["deleted"], "delete propagates")
# files
ok([e["name"] for e in J(call("/api/fs/roots", tok=tok))["roots"]] == ["Docs"], "roots")
ls = J(call("/api/fs/list?path=Docs", tok=tok))["entries"]; ok([e["name"] for e in ls] == ["sub", "a.txt"], "list")
ok(call("/api/fs/get?path=Docs/a.txt", tok=tok)[1] == b"hello rabt", "download")
ok(call("/api/fs/get?path=Docs/../secret.txt", tok=tok)[0] == 404, "traversal blocked")
ok(call("/api/fs/list?path=Docs/..", tok=tok)[0] == 404, "traversal list blocked")
s, body, h = call("/api/fs/get?path=Docs/sub/clip.mp4", tok=tok, headers={"Range": "bytes=10-19"})
ok(s == 206 and body == bytes(range(10, 20)) and h["Content-Range"] == "bytes 10-19/10240", "range request (media seek)")
ok(call("/api/fs/get?path=Docs/a.txt&t=" + tok)[1] == b"hello rabt", "token in query for players")
s, b, _ = call("/api/fs/put?path=Docs&name=up.bin", tok=tok, raw=b"x" * 100000, method="POST", headers={"Content-Type": "application/octet-stream"})
ok(s == 200 and os.path.getsize(os.path.join(share, "up.bin")) == 100000, "upload")
call("/api/fs/put?path=Docs&name=up.bin", tok=tok, raw=b"y", method="POST")
ok(os.path.exists(os.path.join(share, "up (1).bin")), "upload never overwrites")
ok(call("/api/fs/put?path=Docs&name=..%2F..%2Fevil.txt", tok=tok, raw=b"z", method="POST")[0] == 200 and not os.path.exists(os.path.join(tmp, "evil.txt")), "upload name sanitized")
m = J(call("/api/media", tok=tok))["items"]; ok(len(m) == 1 and m[0]["path"] == "Docs/sub/clip.mp4", "media list")
# rc
ok(call("/api/rc", {"action": "vol_up"}, tok)[0] == 200 and st.rc.log[-1]["action"] == "vol_up", "remote control")
st.allow_rc = False; ok(call("/api/rc", {"action": "mute"}, tok)[0] == 403, "remote control toggle off")
# full access (opt-in)
ok(call("/api/fs/list?path=Computer", tok=tok)[0] == 404, "full access off by default")
st.full_access = True
r = J(call("/api/fs/roots", tok=tok)); ok(r["full"] and any(e["name"] == "Computer" for e in r["roots"]), "full access lists whole machine")
ok(call("/api/fs/get?path=Computer" + secret, tok=tok)[1] == b"nope", "full access reads any file")
st.full_access = False
ok(call("/api/fs/get?path=Computer" + secret, tok=tok)[0] == 404, "full access switched off again")
# fast path + latency profile (loopback)
st.allow_rc = True; n0 = len(st.rc.log)
u2 = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
u2.sendto(("%s|m|5|-3" % tok).encode(), ("127.0.0.1", 45997)); u2.sendto(b"badtoken|m|9|9", ("127.0.0.1", 45997)); u2.sendto(("%s|s|2" % tok).encode(), ("127.0.0.1", 45997))
time.sleep(0.3)
new = st.rc.log[n0:]; ok(new == [{"action": "move", "dx": 5, "dy": -3}, {"action": "scroll", "dy": 2}], "udp rc: valid accepted, bad token dropped")
import http.client
t = time.time()
for _ in range(100): call("/api/rc", {"action": "move", "dx": 1, "dy": 1}, tok)
new_conn = (time.time() - t) * 10
cn = http.client.HTTPConnection("127.0.0.1", 45999); t = time.time()
for _ in range(100):
    cn.request("POST", "/api/rc", json.dumps({"action": "move", "dx": 1, "dy": 1}), {"Authorization": "Bearer " + tok}); cn.getresponse().read()
keep = (time.time() - t) * 10
t = time.time()
for _ in range(100): u2.sendto(("%s|m|1|1" % tok).encode(), ("127.0.0.1", 45997))
udp = (time.time() - t) * 10
print("LATENCY ms/event (loopback): new HTTP connection %.2f, keep-alive HTTP %.2f, UDP send %.3f" % (new_conn, keep, udp))
st.allow_rc = False
# discovery
u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); u.settimeout(3)
u.sendto(b"RABT?", ("127.0.0.1", 45998)); d = json.loads(u.recvfrom(512)[0]); ok(d["port"] == 45999, "udp discovery")
# revoke + persistence
st.revoke(tok); ok(call("/api/clip", tok=tok)[0] == 401, "revoked token rejected")
st2 = core.State(path=os.path.join(tmp, "s.json")); ok(len(st2.items) == 2 and st2.roots and st2.full_access is False, "state persists")
host.stop(); print("ALL TESTS PASSED")
