"""Laptop remote control (Windows). Uses ctypes + user32 only. On other systems it
logs the action so the rest of the app can be tested."""
import sys, ctypes

VK = {"vol_up": 0xAF, "vol_down": 0xAE, "mute": 0xAD, "play_pause": 0xB3, "next": 0xB0, "prev": 0xB1,
      "stop": 0xB2, "left": 0x25, "up": 0x26, "right": 0x27, "down": 0x28, "enter": 0x0D, "esc": 0x1B,
      "space": 0x20, "backspace": 0x08, "tab": 0x09, "f5": 0x74, "home": 0x24, "end": 0x23,
      "pageup": 0x21, "pagedown": 0x22, "delete": 0x2E, "win": 0x5B, "alt_tab": None}


class RemoteControl:
    def __init__(self):
        self.win = sys.platform.startswith("win")
        self.log = []
        if self.win:
            self.u = ctypes.windll.user32

    def handle(self, d):
        a = d.get("action", "")
        if not self.win:
            self.log.append(dict(d))
            return
        if a in VK and VK[a] is not None:
            self._key(VK[a])
        elif a == "alt_tab":
            self._key(0x09, mods=[0x12])
        elif a == "move":
            dx, dy = int(d.get("dx", 0)), int(d.get("dy", 0))
            # gentle pointer acceleration: slow = precise, fast flicks cover the screen
            speed = (dx * dx + dy * dy) ** 0.5
            g = 1.0 + min(speed / 18.0, 2.2)
            self.u.mouse_event(0x0001, int(max(-2000, min(2000, dx * g))), int(max(-2000, min(2000, dy * g))), 0, 0)
        elif a == "click":
            b = d.get("button", "left")
            down, up = (0x0002, 0x0004) if b == "left" else (0x0008, 0x0010)
            self.u.mouse_event(down, 0, 0, 0, 0)
            self.u.mouse_event(up, 0, 0, 0, 0)
        elif a == "double_click":
            for _ in range(2):
                self.u.mouse_event(0x0002, 0, 0, 0, 0)
                self.u.mouse_event(0x0004, 0, 0, 0, 0)
        elif a == "scroll":
            self.u.mouse_event(0x0800, 0, 0, int(d.get("dy", 0)) * 40, 0)
        elif a == "text":
            for ch in str(d.get("text", ""))[:500]:
                self._unicode(ch)
        else:
            raise ValueError("unknown action")

    def _key(self, vk, mods=()):
        for m in mods:
            self.u.keybd_event(m, 0, 0, 0)
        self.u.keybd_event(vk, 0, 0, 0)
        self.u.keybd_event(vk, 0, 2, 0)
        for m in reversed(mods):
            self.u.keybd_event(m, 0, 2, 0)

    def _unicode(self, ch):
        # KEYEVENTF_UNICODE via SendInput so Arabic and any other text works
        class KI(ctypes.Structure):
            _fields_ = [("wVk", ctypes.c_ushort), ("wScan", ctypes.c_ushort), ("dwFlags", ctypes.c_ulong),
                        ("time", ctypes.c_ulong), ("dwExtraInfo", ctypes.c_void_p)]

        class MI(ctypes.Structure):
            _fields_ = [("dx", ctypes.c_long), ("dy", ctypes.c_long), ("mouseData", ctypes.c_ulong),
                        ("dwFlags", ctypes.c_ulong), ("time", ctypes.c_ulong), ("dwExtraInfo", ctypes.c_void_p)]

        class U(ctypes.Union):
            _fields_ = [("ki", KI), ("mi", MI)]

        class INP(ctypes.Structure):
            _fields_ = [("type", ctypes.c_ulong), ("u", U)]
        if ch == "\n":
            return self._key(0x0D)
        for flags in (0x0004, 0x0004 | 0x0002):
            i = INP(1, U(ki=KI(0, ord(ch) & 0xFFFF, flags, 0, None)))
            self.u.SendInput(1, ctypes.byref(i), ctypes.sizeof(i))
