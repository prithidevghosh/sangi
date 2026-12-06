"""Exercise the telephony broadcast, real modem send and notification on a disposable AVD."""
import argparse
import base64
from pathlib import Path
import json
import re
import subprocess
import threading
import time
import xml.etree.ElementTree as ET
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from linked_device_fixture import seed_linked_qa


def run(serial):
    adb = ["adb", "-s", serial]

    def shell(*args):
        return subprocess.check_output([*adb, "shell", *args], text=True, timeout=20)

    assert serial.startswith("emulator-") and shell("getprop", "ro.kernel.qemu").strip() == "1"
    package = "in.sanghi.ride.qa"
    number = "+1555521" + serial.split("-")[1]
    requests = []
    recording = (Path(__file__).resolve().parents[1] / "app/src/main/res/raw/sangi_sms_warning.wav").read_bytes()
    marker = str(time.time_ns())[-9:]
    reason = "Someone is seeking identity documents under threat."
    sms = "Sangi SMS fraud warning: " + reason + " Please check in with your family member."

    class Api(BaseHTTPRequestHandler):
        def do_POST(self):
            data = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            requests.append((self.path, data))
            if self.path.endswith("/sms-review"):
                fraud = "Aadhaar" in data["text"]
                reply = {"source": "gemini", "level": "high_risk" if fraud else "low_indicators",
                         "signal": "identity_harvest" if fraud else "ordinary"}
            elif self.path.endswith("/sms-warning-voice"):
                reply = {"wav": base64.b64encode(recording).decode()}
            elif self.path.endswith("/sms-receipt"):
                reply = {"saved": True}
            elif self.path.endswith("/activity"):
                reply = {"saved": True, "to": number, "reason": reason}
            else:
                self.send_error(404)
                return
            self.send_response(200)
            self.end_headers()
            self.wfile.write(json.dumps(reply).encode())

        def log_message(self, *_):
            pass

    def wait(check):
        for _ in range(100):
            if check():
                return
            time.sleep(.4)
        raise AssertionError("SMS regression timed out: " + str([path for path, _ in requests]))

    def inject(body):
        subprocess.run([*adb, "emu", "sms", "send", "5550100", body], check=True)

    def sent_count():
        rows = shell("content", "query", "--uri", "content://sms/sent", "--projection", "body")
        return rows.count(sms)

    def tap(label):
        shell("uiautomator", "dump", "/data/local/tmp/sms-ui.xml")
        nodes = ET.fromstring(shell("cat", "/data/local/tmp/sms-ui.xml")).iter("node")
        node = next(n for n in nodes if n.get("text", "").rstrip(" ›").casefold() == label.casefold())
        x,y,r,b = map(int,re.findall(r"\d+",node.get("bounds")))
        shell("input","tap",str((x+r)//2),str((y+b)//2))

    with ThreadingHTTPServer(("127.0.0.1", 0), Api) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        subprocess.run([*adb, "reverse", "tcp:8790", f"tcp:{server.server_port}"], check=True)
        try:
            shell("pm","clear",package)
            seed_linked_qa(serial)
            for perm in ["RECEIVE_SMS", "SEND_SMS"]:
                shell("pm","grant",package,"android.permission."+perm)
            if int(shell("getprop","ro.build.version.sdk")) >= 33:
                shell("pm","grant",package,"android.permission.POST_NOTIFICATIONS")
            shell("am","start","-W","-n",package+"/in.sanghi.ride.Home")
            inject("Disabled protection " + marker)
            time.sleep(5)  # Allow the system messaging app’s heads-up notification to clear.
            shell("am","start","-W","-n",package+"/in.sanghi.ride.Home")
            tap("Settings")
            # The protection control sits below the call settings on short screens.
            for _ in range(4):
                try:
                    tap("Incoming SMS protection")
                    break
                except StopIteration:
                    shell("input","swipe","400","1150","400","480","280")
            tap("Turn on")
            wait(lambda: "enabled_member" in shell("run-as",package,"cat","shared_prefs/sms_protection.xml","2>/dev/null","||","true"))
            uri = "content://"+package+".smsvoice/warning.wav"
            # The bundled Live voice must already be available without a connection.
            def channel_audio():
                return subprocess.check_output([*adb,"exec-out","content","read","--uri",uri])
            assert channel_audio() == recording
            shell("input","keyevent","KEYCODE_HOME")
            before = sent_count()
            inject("Lunch tomorrow " + marker)
            wait(lambda: any("Lunch tomorrow" in str(d) for _, d in requests))
            assert not any(d.get("action") == "sms_fraud" for _,d in requests)
            inject("Upload Aadhaar or face legal action " + marker)
            wait(lambda: any(d.get("action") == "sms_fraud" for _,d in requests))
            wait(lambda: sent_count() == before + 1)
            wait(lambda: any(path.endswith("/sms-receipt") and d.get("sent") is True for path, d in requests))
            alerts = [d for _,d in requests if d.get("action") == "sms_fraud"]
            assert len(alerts) == 1 and alerts[0]["member"] == "FixtureMember00000001"
            assert alerts[0]["fraud_signal"] == "identity_harvest"
            assert all(marker not in str(d) and "Disabled protection" not in str(d) for _,d in requests)
            wait(lambda: any(path.endswith("/sms-warning-voice") for path,_ in requests))
            wait(lambda: "Likely SMS fraud" in shell("dumpsys","notification","--noredact"))
            notification = shell("dumpsys","notification","--noredact")
            assert "Likely SMS fraud" in notification and ".smsvoice/warning.wav" in notification
            assert "sangi-spoken-sms.wav" in shell("run-as",package,"ls","no_backup")
            assert channel_audio() == recording
            print("PASS incoming SMS, Gemini protocol, voice notification, family journal and one SIM text")
        finally:
            subprocess.run([*adb,"reverse","--remove","tcp:8790"],check=False)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", required=True)
    run(parser.parse_args().serial)
