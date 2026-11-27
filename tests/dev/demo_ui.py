"""Starts the real host + UI with demo data (no window). Used for screenshots."""
import sys, os, time, threading
sys.path.insert(0, "/tmp/rabt/windows")
import rabt_core as core, rabt_ui
os.makedirs("/tmp/demo/Movies", exist_ok=True)
if os.path.exists("/tmp/demo/state.json"): os.remove("/tmp/demo/state.json")
st = core.State(path="/tmp/demo/state.json", name="Ahmed-Laptop")
st.roots = [{"name": "Movies", "path": "/tmp/demo/Movies"}, {"name": "Documents", "path": "/home/ahmed/Documents"}]
st.tokens = {"tok1": {"name": "Pixel 7", "added": 1}, "tok2": {"name": "Galaxy A54", "added": 2}}
st.merge_items([{"id": "a", "kind": "note", "title": "Grocery ideas", "body": "eggs, bread, coffee", "updated": 1000},
                {"id": "b", "kind": "task", "title": "Finish report", "done": False, "body": "Send to Dr. Mona by Sunday", "updated": 2000},
                {"id": "c", "kind": "task", "title": "Call Mona", "done": True, "updated": 1500}])
st.clip_from_host("old copy"); st.clip_from_phone("https://example.com/article-from-the-phone")
st.pair_code = "483920"; st.pair_expires = time.time() + 272
ui = rabt_ui.Ui(st, port=int(sys.argv[1]) if len(sys.argv) > 1 else 45497)
ui.key = "demo"
ui.keep_bg = True
ui.clip = type("C", (), {"get": lambda s: None, "set": lambda s, t: None})()
ui.start()
if len(sys.argv) > 2:
    st.transfer = {"name": "Holiday-video-2026.mp4", "done": 41 * 2**20, "total": 120 * 2**20, "t0": time.time() - 6, "dir": "in"}
print("ready", flush=True)
time.sleep(600)
