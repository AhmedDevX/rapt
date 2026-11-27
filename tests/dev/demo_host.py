"""Starts a real Rabt host with demo data on 127.0.0.1:45455. Used for Android screenshot tests.
Usage: python tests/demo_host.py [pair-code]   (prints nothing, runs until killed)"""
import os, sys, time, tempfile
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "windows"))
import rabt_core as core
from rabt_rc import RemoteControl
d = tempfile.mkdtemp()
for name, files in {"Movies": ["Holiday.mp4", "Lecture 03.mkv"], "Documents": ["Report.docx", "CV.pdf", "notes.txt"]}.items():
    os.makedirs(os.path.join(d, name), exist_ok=True)
    for i, f in enumerate(files):
        open(os.path.join(d, name, f), "wb").write(b"x" * (1024 * 300 * (i + 1) * (40 if f.endswith(("mp4", "mkv")) else 1)))
st = core.State(path=os.path.join(d, "s.json"), name="Ahmed-Laptop")
st.roots = [{"name": "Movies", "path": os.path.join(d, "Movies")}, {"name": "Documents", "path": os.path.join(d, "Documents")}]
st.rc = RemoteControl()
now = int(time.time() * 1000)
st.merge_items([{"id": "a", "kind": "note", "title": "Grocery ideas", "body": "eggs, bread, coffee", "updated": now - 5000},
                {"id": "b", "kind": "task", "title": "Finish the report", "body": "Send to Dr. Mona by Sunday", "updated": now - 3000},
                {"id": "c", "kind": "task", "title": "Call Mona", "done": True, "updated": now - 4000}])
st.clip_from_host("https://example.com/article-copied-on-the-laptop")
st.new_pair_code(); st.pair_code = sys.argv[1] if len(sys.argv) > 1 else "123456"
core.Host(st).start()
print("demo host ready", flush=True)
while True: time.sleep(3600)
