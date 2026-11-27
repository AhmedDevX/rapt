import sys, os, json, time, tempfile, urllib.request, urllib.error
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "windows"))
import rabt_core as core, rabt_ui
d = tempfile.mkdtemp()
st = core.State(path=os.path.join(d, "s.json"), name="T")
ui = rabt_ui.Ui(st, port=45591); ui.start()
B = "http://127.0.0.1:45591"
def req(path, data=None, cookie=None, host=None, origin=None):
    r = urllib.request.Request(B + path, data=json.dumps(data).encode() if data is not None else None)
    if cookie: r.add_header("Cookie", "rabt_ui=" + cookie)
    if host: r.add_header("Host", host)
    if origin: r.add_header("Origin", origin)
    try:
        with urllib.request.urlopen(r) as x: return x.status, x.read(), x.headers
    except urllib.error.HTTPError as e: return e.code, e.read(), e.headers
def ok(c, m): print(("PASS " if c else "FAIL ") + m); assert c, m
ok(req("/api/state")[0] == 403, "state needs cookie")
ok(req("/?k=wrong")[0] == 403, "index needs key")
import http.client
c = http.client.HTTPConnection("127.0.0.1", 45591); c.request("GET", "/?k=" + ui.key); r = c.getresponse()
ok(r.status == 302 and r.getheader("Location") == "/" and "HttpOnly" in r.getheader("Set-Cookie"), "key exchanged for cookie, redirect to clean URL")
s, body, h = req("/", cookie=ui.key); ok(s == 200 and b"Rabt" in body, "clean URL with cookie serves the app")
s, body, h = req("/"); ok(s == 403 and b"out of date" in body, "no cookie gives friendly page")
ok(req("/api/state", cookie=ui.key, host="evil.example:45591")[0] == 403, "bad Host rejected (DNS rebinding)")
ok(req("/api/act", {"op": "quit"}, cookie=ui.key, origin="http://evil.example")[0] == 403, "foreign Origin rejected")
snap = json.loads(req("/api/state", cookie=ui.key)[1]); ok(snap["name"] == "T" and not snap["full"], "snapshot")
act = lambda o: json.loads(req("/api/act", o, cookie=ui.key)[1])
act({"op": "set", "key": "full", "value": True}); ok(st.full_access, "full access on")
act({"op": "set", "key": "full", "value": False}); ok(not st.full_access, "full access off")
act({"op": "set", "key": "rc", "value": False}); ok(not st.allow_rc, "rc off")
os.makedirs(os.path.join(d, "share")); act({"op": "add_root", "path": os.path.join(d, "share")}); ok(len(st.roots) == 1 and st.roots[0]["name"] == "share", "add root")
ok(act({"op": "add_root", "path": "/nope/x"})["ok"] is False, "bad root refused")
act({"op": "del_root", "index": 0}); ok(not st.roots, "del root")
r = act({"op": "save_item", "kind": "task", "title": "Hi", "body": "b"}); iid = r["id"]; ok(st.items[iid]["kind"] == "task", "save item")
act({"op": "toggle_done", "id": iid}); ok(st.items[iid]["done"], "toggle")
act({"op": "delete_item", "id": iid}); ok(st.items[iid]["deleted"], "delete")
act({"op": "send_phone", "text": "hello"}); ok(st.clip["text"] == "hello" and st.clip["from"] == "laptop", "send to phone")
st.new_pair_code(); tok = st.try_pair(st.pair_code, "Pixel"); snap = json.loads(req("/api/state", cookie=ui.key)[1])
ok(len(snap["phones"]) == 1 and tok not in json.dumps(snap), "phone listed, token never exposed")
act({"op": "revoke", "id": snap["phones"][0]["id"]}); ok(not st.tokens, "revoke")
ok(any(e["kind"] == "paired" for e in snap["events"]), "paired event reaches UI")
print("UI TESTS PASSED")
