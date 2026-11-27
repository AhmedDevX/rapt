"""Rabt for Windows (laptop side).  Run:  py rabt_host.py   (or double-click run.bat)
Python 3.9+ standard library only. The window is a chromeless Edge/Chrome app window."""
import os, sys, json, time, threading
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rabt_core as core
import rabt_ui
from rabt_rc import RemoteControl


def reopen_existing():
    """Another Rabt is already running: just open its window again."""
    try:
        with open(os.path.join(core.config_dir(), "ui.json")) as f:
            d = json.load(f)
        rabt_ui.open_window("http://127.0.0.1:%d/?k=%s" % (d["port"], d["key"]))
        return True   # a message was already shown if no browser exists
    except Exception:
        return False


def main():
    st = core.State()
    st.rc = RemoteControl()
    ui = rabt_ui.Ui(st)
    try:
        ui.start()
    except OSError:
        if reopen_existing():
            return
        ui.port = 0
        ui.httpd = None
        ui.port = 0
        raise SystemExit("Rabt is already running, but its window could not be reopened. Close it from Task Manager (python) and try again.")
    host = core.Host(st)
    try:
        host.start()
    except OSError as e:
        print("Could not start the phone server:", e)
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
