"""Ende-zu-Ende-Test mit einem echten Home-Assistant-Kern.

Startet den Demo-Satelliten (verschlüsselt), richtet ihn über den Config-Flow der
ESPHome-Integration ein und prüft Entities, Befehle, Kamera und Geräte-Aktionen.

    pip install homeassistant home-assistant-frontend numpy PyTurboJPEG
    python tests/integration/test_homeassistant.py [pfad/zum/demo]
"""
import asyncio
import base64
import logging
import os
import subprocess
import sys
import shutil
import tempfile

from homeassistant import bootstrap, runner
from homeassistant.helpers import entity_registry as er

logging.basicConfig(level=logging.ERROR)
DEMO = sys.argv[1] if len(sys.argv) > 1 else "android/demo/build/install/demo/bin/demo"
PORT = 16053
KEY = base64.b64encode(os.urandom(32)).decode()


async def main() -> int:
    proc = subprocess.Popen([DEMO, "--port", str(PORT), "--psk", KEY], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    while True:
        line = proc.stdout.readline()
        if line.startswith("READY"):
            break
        if not line and proc.poll() is not None:
            raise SystemExit("Demo-Satellit startet nicht")
    cfg = tempfile.mkdtemp(prefix="ha-")
    root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    shutil.copytree(os.path.join(root, "custom_components"), os.path.join(cfg, "custom_components"))
    with open(os.path.join(cfg, "configuration.yaml"), "w") as f:
        f.write("homeassistant:\n  name: Test\n  latitude: 52.5\n  longitude: 13.4\n  elevation: 0\n"
                "  unit_system: metric\n  time_zone: Europe/Berlin\nhttp:\n  server_port: 18123\n"
                "input_boolean:\n  demo:\n    initial: false\n")
    hass = await bootstrap.async_setup_hass(runner.RuntimeConfig(config_dir=cfg, safe_mode=False, skip_pip=True))
    await hass.async_start()
    await hass.async_block_till_done()
    fails = []

    def check(name, cond):
        print(("OK   " if cond else "FAIL ") + name, flush=True)
        if not cond:
            fails.append(name)

    async def settle(t=1.5):
        await asyncio.sleep(t)
        await hass.async_block_till_done()

    try:
        r = await hass.config_entries.flow.async_init("esphome", context={"source": "user"}, data={"host": "127.0.0.1", "port": PORT})
        check(f"HA fragt nach dem Schlüssel ({r.get('step_id')})", r.get("step_id") == "encryption_key")
        r = await hass.config_entries.flow.async_configure(r["flow_id"], {"noise_psk": "A" * 43 + "="})
        check("Falscher Schlüssel wird abgelehnt", r.get("type") == "form" and r.get("errors"))
        r = await hass.config_entries.flow.async_configure(r["flow_id"], {"noise_psk": KEY})
        check("Gerät mit Schlüssel hinzugefügt", r.get("type") == "create_entry")
        entry = hass.config_entries.async_entries("esphome")[0]
        if not entry.options.get("allow_service_calls"):
            hass.config_entries.async_update_entry(entry, options={**entry.options, "allow_service_calls": True})

        reg = er.async_get(hass)
        ents = []
        for _ in range(30):
            await settle(1)
            ids = {e.entity_id for e in reg.entities.values() if e.platform == "esphome"}
            ents = [s for s in hass.states.async_all() if s.entity_id in ids]
            if len(ents) >= 13:
                break
        for s in sorted(ents, key=lambda s: s.entity_id):
            print(f"       {s.entity_id} = {s.state} {s.attributes.get('unit_of_measurement', '')}")
        check(f"{len(ents)} Entities in HA", len(ents) >= 13)

        def first(domain):
            return next((s.entity_id for s in ents if s.entity_id.startswith(domain + ".")), None)

        sw = first("switch")
        before = hass.states.get(sw).state
        await hass.services.async_call("switch", "toggle", {"entity_id": sw}, blocking=True)
        await settle()
        check(f"Schalter umgeschaltet ({before} -> {hass.states.get(sw).state})", hass.states.get(sw).state != before)

        light = first("light")
        await hass.services.async_call("light", "turn_on", {"entity_id": light, "brightness_pct": 40}, blocking=True)
        await settle()
        st = hass.states.get(light)
        check(f"Bildschirm-Licht an, Helligkeit {st.attributes.get('brightness')}", st.state == "on" and abs((st.attributes.get("brightness") or 0) - 102) <= 2)

        num = first("number")
        await hass.services.async_call("number", "set_value", {"entity_id": num, "value": 75}, blocking=True)
        await settle()
        check(f"Obergrenze gesetzt ({hass.states.get(num).state})", float(hass.states.get(num).state) == 75)

        sel = first("select")
        opts = hass.states.get(sel).attributes.get("options", [])
        if len(opts) > 1:
            await hass.services.async_call("select", "select_option", {"entity_id": sel, "option": opts[1]}, blocking=True)
            await settle()
            check(f"Auswahl gesetzt ({hass.states.get(sel).state})", hass.states.get(sel).state == opts[1])

        from homeassistant.components.camera import async_get_image
        img = await async_get_image(hass, first("camera"))
        check(f"Kamerabild ({len(img.content)} Bytes JPEG)", img.content[:2] == b"\xff\xd8")

        services = hass.services.async_services().get("esphome", {})
        svc = next((s for s in services if s.endswith("send_ir")), None)
        check(f"Geräte-Aktion als HA-Aktion vorhanden ({svc})", svc is not None)
        if svc:
            await hass.services.async_call("esphome", svc, {"frequency": 38000, "pattern": "9000,4500"}, blocking=True)
            await settle()
            done = [t.entity_id for t in hass.states.async_all("text") if t.state == "IR 38000 9000,4500"]
            check(f"Aktion ausgeführt ({done})", bool(done))

        # Rückkanal: Gerät ruft eine HA-Aktion auf (so schaltet es z. B. die Steckdose) ...
        btn = next(s.entity_id for s in ents if s.entity_id.startswith("button.") and "aktion" in s.entity_id)
        await hass.services.async_call("button", "press", {"entity_id": btn}, blocking=True)
        await settle(2)
        check(f"Gerät schaltet HA-Entity (input_boolean.demo = {hass.states.get('input_boolean.demo').state})", hass.states.get("input_boolean.demo").state == "on")
        # ... und bekommt HA-Zustände (so kommt z. B. der PV-Überschuss aufs Gerät)
        echo = next(s.entity_id for s in ents if s.entity_id.startswith("sensor.") and "ha_zustand" in s.entity_id)
        check(f"Gerät sieht HA-Zustand ({hass.states.get(echo).state})", hass.states.get(echo).state == "on")

        # Flotten-Integration (custom_components/phone_revive)
        r = await hass.config_entries.flow.async_init("phone_revive", context={"source": "user"})
        r = await hass.config_entries.flow.async_configure(r["flow_id"], {})
        check("Flotten-Integration eingerichtet", r.get("type") == "create_entry")
        await settle(2)
        fleet = hass.states.get("sensor.phone_revive_gerate")
        check(f"Flotte: {fleet.state if fleet else None} Gerät, Attribute {dict(fleet.attributes).get('Demo Satellit') if fleet else None}",
              fleet is not None and fleet.state == "1" and "akku" in fleet.attributes.get("Demo Satellit", {}))
        online = hass.states.get("sensor.phone_revive_gerate_online")
        check(f"Flotte: online = {online.state if online else None}", online is not None and online.state == "1")
        await hass.services.async_call("phone_revive", "set_compute_allowed", {"allowed": False}, blocking=True)
        await settle()
        check(f"Flotte: Rechnen auf allen Geräten aus ({hass.states.get(sw).state})", hass.states.get(sw).state == "off")
        await hass.services.async_call("phone_revive", "set_compute_allowed", {"allowed": True}, blocking=True)
        await settle()
        check(f"Flotte: Rechnen auf allen Geräten an ({hass.states.get(sw).state})", hass.states.get(sw).state == "on")

        bat = next(s.entity_id for s in ents if s.entity_id.startswith("sensor.") and s.attributes.get("unit_of_measurement") == "%")
        v1 = hass.states.get(bat).state
        await settle(4)
        check(f"Zustände kommen laufend an (Akku {v1} -> {hass.states.get(bat).state})", hass.states.get(bat).state != v1)
    finally:
        await hass.async_stop()
        proc.terminate()
    print("\nAlles OK" if not fails else f"\n{len(fails)} Fehler")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
