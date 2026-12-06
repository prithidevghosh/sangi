"""Check first-run pilot activation and recovery using a development build and test-only TLS."""
import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import ssl
import subprocess
from threading import Thread
import time
from xml.etree import ElementTree as ET


class Activation(BaseHTTPRequestHandler):
    def reply(self, status, data):
        self.send_response(status)
        self.end_headers()
        self.wfile.write(json.dumps(data).encode())

    def do_GET(self):
        self.reply(200, self.server.link if self.path == "/v1/family/device" else {})

    def do_DELETE(self):
        self.server.link = {}
        self.reply(200, {})

    def do_POST(self):
        code = json.loads(self.rfile.read(int(self.headers["Content-Length"]))).get("code")
        if not re.fullmatch(r"Bearer [A-Za-z0-9_-]{43}", self.headers.get("Authorization", "")):
            return self.reply(401, {})
        if code != "BCDEFGHJKLMN" or self.server.consumed:
            return self.reply(404, {})
        if self.path == "/v1/family/invitation":
            return self.reply(200, {"family": "Test family", "member": "Test elder"})
        if self.path == "/v1/family/device":
            self.server.consumed = True
            self.server.link = {"name": "Test family", "member": "FixtureMember00000001"}
            return self.reply(200, self.server.link)
        self.reply(404, {})

    def log_message(self, *args):
        pass


def exercise(serial, tls_dir):
    def adb(*args):
        return subprocess.check_output(["adb", "-s", serial, *args], text=True, timeout=20).strip()

    if not serial.startswith("emulator-") or adb("shell", "getprop", "ro.kernel.qemu") != "1":
        raise ValueError("Use a disposable emulator")
    pkg = "in.sanghi.mobile"

    def open_home():
        adb("shell", "am", "start", "-W", "-n", pkg + "/in.sanghi.ride.Home")

    def control(text, tap=False, field=False, retry_join=False):
        labels = set()
        for attempt in range(8):
            output = adb("shell", "uiautomator", "dump", "/data/local/tmp/activation.xml")
            if "dumped" not in output.lower():
                time.sleep(.3)
                continue
            nodes = list(ET.fromstring(adb("shell", "cat", "/data/local/tmp/activation.xml")).iter("node"))
            # A cold CI emulator can put the launcher's ANR dialog over first-run activation.
            labels = {n.get("text") for n in nodes}
            if labels.intersection({"Quickstep isn't responding", "Pixel Launcher isn't responding"}):
                close = next((n for n in nodes if n.get("package") == "android" and n.get("text") == "Close app"), None)
                if close is not None:
                    x, y, r, b = map(int, re.findall(r"\d+", close.get("bounds")))
                    adb("shell", "input", "tap", str((x+r)//2), str((y+b)//2))
                    open_home()
                    continue
            bounds = next((n.get("bounds") for n in nodes if (n.get("class") == "android.widget.EditText" if field else text.casefold() in (n.get("text", "").casefold(), n.get("content-desc", "").casefold()))
                           and n.get("enabled") == "true" and (not tap or n.get("clickable") == "true")), None)
            if (field or retry_join) and attempt in (2, 5) and "Join a family" in labels and bounds is None:
                # A cold emulator can expose the home layout before its first tap is dispatched.
                control("Join a family", tap=True)
            if bounds:
                if tap:
                    x, y, right, bottom = map(int, re.findall(r"\d+", bounds))
                    adb("shell", "input", "tap", str((x + right) // 2), str((y + bottom) // 2))
                return
            time.sleep(.2)
        focus = [s.strip() for s in adb("shell", "dumpsys", "window").splitlines() if "mCurrentFocus=" in s]
        raise AssertionError(f"Missing Android control {text}; focus={focus}, visible labels={labels}")

    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(tls_dir / "cert.pem", tls_dir / "key.pem")
    with ThreadingHTTPServer(("127.0.0.1", 8791), Activation) as server:
        server.link, server.consumed = {}, False
        server.socket = context.wrap_socket(server.socket, server_side=True)
        Thread(target=server.serve_forever, daemon=True).start()
        adb("reverse", "tcp:8791", "tcp:8791")
        try:
            adb("shell", "pm", "clear", pkg)
            adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
            adb("shell", "wm", "dismiss-keyguard")
            open_home()
            control("Join a family", tap=True)
            control("Scan QR code", retry_join=True)
            control("Pairing code", tap=True, field=True)
            adb("shell", "input", "text", "AAAAAAAAAAAA")
            adb("shell", "input", "keyevent", "KEYCODE_BACK")
            control("Enter code", tap=True)
            control("This invite is invalid or already used. Ask your family for a new code.")
            adb("shell", "am", "force-stop", pkg)
            open_home()
            control("Join a family", tap=True)
            control("Pairing code", tap=True, field=True)
            adb("shell", "input", "text", "BCDEFGHJKLMN")
            adb("shell", "input", "keyevent", "KEYCODE_BACK")
            control("Enter code", tap=True)
            control("Share activity with Test family?")
            assert not server.consumed
            control("Start sharing", tap=True)
            control("Talk to Sangi")
            adb("shell", "am", "force-stop", pkg)
            open_home()
            control("Talk to Sangi")
            control("Settings", tap=True)
            control("Manage family sharing", tap=True)
            control("Stop sharing", tap=True)
            control("Leave family", tap=True)
            control("Scan QR code")
            assert not server.link
            adb("shell", "am", "force-stop", pkg)
            open_home()
            control("Join a family")
        finally:
            adb("reverse", "--remove", "tcp:8791")
            server.shutdown()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", required=True)
    parser.add_argument("--tls-dir", type=Path, required=True)
    options = parser.parse_args()
    exercise(options.serial, options.tls_dir)
