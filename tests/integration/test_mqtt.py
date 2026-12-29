"""Integrationstest: Demo-Satellit gegen einen echten MQTT-Broker (amqtt).

Prüft HA-Discovery, Zustände und Befehle, so wie Home Assistant sie nutzt.
Aufruf:  python tests/integration/test_mqtt.py <pfad/zu/core/bin/core>
"""
import json
import socket
import subprocess
import sys
import time

import paho.mqtt.client as mqtt

CORE = sys.argv[1] if len(sys.argv) > 1 else "android/demo/build/install/demo/bin/demo"


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


mqtt_port = free_port()
broker_cfg = f"/tmp/amqtt-{mqtt_port}.yaml"
open(broker_cfg, "w").write(
    f"listeners:\n  default:\n    type: tcp\n    bind: 127.0.0.1:{mqtt_port}\n"
    "plugins:\n  amqtt.plugins.authentication.AnonymousAuthPlugin:\n    allow_anonymous: true\n"
)
amqtt_bin = sys.executable.replace("python", "amqtt") if "python" in sys.executable else "amqtt"
broker = subprocess.Popen([amqtt_bin, "-c", broker_cfg], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
time.sleep(2.5)
demo = subprocess.Popen([CORE, "--port", str(free_port()), "--mqtt", f"tcp://127.0.0.1:{mqtt_port}"],
                        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
try:
    msgs: dict[str, bytes] = {}
    c = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id="ha-test")
    c.on_message = lambda cl, u, m: msgs.__setitem__(m.topic, m.payload)
    c.connect("127.0.0.1", mqtt_port)
    c.subscribe("homeassistant/#")
    c.subscribe("phonerevive/#")
    c.loop_start()

    def wait(pred, timeout=20.0, what=""):
        end = time.time() + timeout
        while time.time() < end:
            if pred():
                return
            time.sleep(0.2)
        raise AssertionError(f"Zeitüberschreitung: {what}; Topics: {sorted(msgs)[:40]}")

    wait(lambda: msgs.get("phonerevive/demo-satellit/status") == b"online", what="online")
    wait(lambda: "homeassistant/switch/demo-satellit/compute_allowed/config" in msgs, what="Discovery")
    cfg = json.loads(msgs["homeassistant/sensor/demo-satellit/battery_level/config"])
    assert cfg["unique_id"] == "demo-satellit_battery_level" and cfg["device_class"] == "battery", cfg
    light = json.loads(msgs["homeassistant/light/demo-satellit/screen/config"])
    assert light["schema"] == "json" and light["brightness"] is True, light
    wait(lambda: "phonerevive/demo-satellit/battery_level/state" in msgs, what="Akkustand")

    c.publish("phonerevive/demo-satellit/compute_allowed/set", "ON")
    wait(lambda: msgs.get("phonerevive/demo-satellit/compute_allowed/state") == b"ON", what="Schalter")
    c.publish("phonerevive/demo-satellit/screen/set", json.dumps({"state": "ON", "brightness": 51}))
    wait(lambda: json.loads(msgs.get("phonerevive/demo-satellit/screen/state", b"{}")).get("brightness") == 51, what="Licht")
    c.publish("phonerevive/demo-satellit/say/set", "Guten Morgen")
    wait(lambda: msgs.get("phonerevive/demo-satellit/say/state") == "Guten Morgen".encode(), what="Text")
    print(f"OK (MQTT): {sum(1 for t in msgs if t.endswith('/config'))} Discovery-Einträge, Befehle funktionieren")
    c.loop_stop()
finally:
    demo.terminate()
    broker.terminate()
    demo.wait(5)
    broker.wait(5)
