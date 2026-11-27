"""Rabt for Windows (laptop side).  Run:  py rabt_host.py   (or double-click run.bat)
Python 3.9+ standard library only. The window is a chromeless Edge/Chrome app window."""
import os, sys, json, time, threading
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rabt_core as core
import rabt_ui
from rabt_rc import RemoteControl


def existing_instance_url():
    """URL of an already running Rabt window server that accepts its own key, or None."""
    import http.client
    try:
        with open(os.path.join(core.config_dir(), "ui.json")) as f:
            d = json.load(f)
        c = http.client.HTTPConnection("127.0.0.1", int(d["port"]), timeout=2)
        c.request("GET", "/?k=" + d["key"])
        r = c.getresponse()
        r.read()
        if r.status == 302:
            return "http://127.0.0.1:%d/?k=%s" % (d["port"], d["key"])
    except Exception:
        pass
    return None


def main():
    url = existing_instance_url()
    if url:                       # Rabt is already running: just show its window again
        rabt_ui.open_window(url)
        return
    st = core.State()
    st.rc = RemoteControl()
    ui = rabt_ui.Ui(st)
    try:
        ui.start()
    except OSError as e:
        rabt_ui.message_box("Rabt", "Rabt could not start its window server (%s).\nAn older Rabt may still be running. Close Rabt.exe in Task Manager and start it again." % e)
        os._exit(1)
    host = core.Host(st)
    try:
        host.start()
    except OSError as e:
        rabt_ui.message_box("Rabt", "Rabt could not open its phone port 45455 (%s).\nAn older Rabt is probably still running. Close Rabt.exe (and python) in Task Manager, then start Rabt again." % e)
        os._exit(1)
    st.new_pair_code()
    done = threading.Event()
    def quit_():
        try: host.stop()
        except Exception: pass
        st.save(); done.set()
    ui.quit_cb = quit_
    if not rabt_ui.open_window(ui.url()):
        quit_(); time.sleep(0.2); os._exit(1)
    done.wait()
    time.sleep(0.2)
    os._exit(0)


if __name__ == "__main__":
    main()
