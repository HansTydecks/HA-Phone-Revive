"""Ende-zu-Ende-Test: echter Home-Assistant-Kern gegen die App auf einem Android-Gerät/Emulator.

Die App muss eingerichtet sein (Wizard, ESPHome verschlüsselt). Für den Emulator:

    adb forward tcp:16053 tcp:6053 && adb forward tcp:18080 tcp:8080
    python tests/integration/test_android_device.py 127.0.0.1 16053 <schlüssel> [emulator-5554]

Mit Emulator-Seriennummer werden zusätzlich Akkustand und Sensoren über die Emulator-Konsole
verstellt (Ladewunsch → HA schaltet die Steckdose; Helligkeit; Annäherung).
"""
import asyncio
import logging
import os
import shutil
import subprocess
import sys
import tempfile
import urllib.request

from homeassistant import bootstrap, runner
from homeassistant.helpers import entity_registry as er

logging.basicConfig(level=logging.ERROR)
HOST, PORT, KEY = sys.argv[1], int(sys.argv[2]), sys.argv[3]
EMU = sys.argv[4] if len(sys.argv) > 4 else None
ADB = os.environ.get("ADB", "adb")


def emu(*args):
    subprocess.run([ADB, "-s", EMU, "emu", *args], capture_output=True, timeout=30)


async def main() -> int:
    cfg = tempfile.mkdtemp(prefix="ha-")
    root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    shutil.copytree(os.path.join(root, "custom_components"), os.path.join(cfg, "custom_components"))
    with open(os.path.join(cfg, "configuration.yaml"), "w") as f:
        f.write("homeassistant:\n  name: Test\n  latitude: 52.5\n  longitude: 13.4\n  elevation: 0\n"
                "  unit_system: metric\n  time_zone: Europe/Berlin\nhttp:\n  server_port: 18124\n"
                "input_boolean:\n  steckdose:\n    initial: false\n")
    hass = await bootstrap.async_setup_hass(runner.RuntimeConfig(config_dir=cfg, safe_mode=False, skip_pip=True))
    await hass.async_start()
    await hass.async_block_till_done()
    fails = []

    def check(name, cond):
        print(("OK   " if cond else "FAIL ") + name, flush=True)
        if not cond:
            fails.append(name)

    async def settle(t=2.0):
        await asyncio.sleep(t)
        await hass.async_block_till_done()

    async def wait_for(pred, timeout=60):
        for _ in range(int(timeout / 2)):
            if pred():
                return True
            await settle(2)
        return pred()

    try:
        r = await hass.config_entries.flow.async_init("esphome", context={"source": "user"}, data={"host": HOST, "port": PORT})
        check(f"HA fragt nach dem Schlüssel ({r.get('step_id')})", r.get("step_id") == "encryption_key")
        r = await hass.config_entries.flow.async_configure(r["flow_id"], {"noise_psk": KEY})
        check(f"Gerät hinzugefügt ({r.get('title')})", r.get("type") == "create_entry")
        entry = hass.config_entries.async_entries("esphome")[0]
        hass.config_entries.async_update_entry(entry, options={**entry.options, "allow_service_calls": True})
        await hass.config_entries.async_reload(entry.entry_id)

        reg = er.async_get(hass)

        def by_key(key):
            return next((e.entity_id for e in reg.entities.values() if e.platform == "esphome" and e.unique_id.endswith("-" + key)), None)

        def state(key):
            eid = by_key(key)
            st = hass.states.get(eid) if eid else None
            return st.state if st else None

        await wait_for(lambda: state("battery_level") not in (None, "unavailable", "unknown"), 90)
        ents = [s for s in hass.states.async_all() if s.entity_id in {e.entity_id for e in reg.entities.values() if e.platform == "esphome"}]
        for s in sorted(ents, key=lambda s: s.entity_id):
            print(f"       {s.entity_id} = {s.state[:60]} {s.attributes.get('unit_of_measurement', '')}")
        check(f"{len(ents)} Entities in HA", len(ents) >= 25)
        check(f"Akkustand vom Gerät ({state('battery_level')} %)", state("battery_level") not in (None, "unavailable", "unknown"))
        check(f"Android-Version ({state('android_version')})", bool(state("android_version")) and state("android_version") != "unknown")

        light = by_key("screen")
        if light:
          await hass.services.async_call("light", "turn_off", {"entity_id": light}, blocking=True)
          ok = await wait_for(lambda: hass.states.get(light).state == "off", 20)
          check("Bildschirm aus", ok)
          await hass.services.async_call("light", "turn_on", {"entity_id": light, "brightness_pct": 40}, blocking=True)
          ok = await wait_for(lambda: hass.states.get(light).state == "on", 20)
          check(f"Bildschirm an, Helligkeit {hass.states.get(light).attributes.get('brightness')}", ok)

        if by_key("camera"):
            from homeassistant.components.camera import async_get_image
            img = None
            for _ in range(10):
                try:
                    img = await async_get_image(hass, by_key("camera"), timeout=20)
                    if img.content[:2] == b"\xff\xd8":
                        break
                except Exception as e:  # noqa: BLE001
                    print("       Kamera:", e)
                await settle(3)
            check(f"Kamerabild über ESPHome ({len(img.content) if img else 0} Bytes JPEG)", img is not None and img.content[:2] == b"\xff\xd8")
            try:
                data = await hass.async_add_executor_job(lambda: urllib.request.urlopen(f"http://{HOST}:18080/snapshot", timeout=20).read())
                check(f"MJPEG-Server /snapshot ({len(data)} Bytes)", data[:2] == b"\xff\xd8")
            except Exception as e:  # noqa: BLE001
                check(f"MJPEG-Server /snapshot ({e})", False)

        upper = by_key("charge_upper")
        await hass.services.async_call("number", "set_value", {"entity_id": upper, "value": 75}, blocking=True)
        ok = await wait_for(lambda: hass.states.get(upper).state == "75.0", 20)
        check(f"Obergrenze gesetzt ({hass.states.get(upper).state})", ok)

        if by_key("say"):
            await hass.services.async_call("text", "set_value", {"entity_id": by_key("say"), "value": "Hallo vom Test"}, blocking=True)
            await settle(3)
            mp = hass.states.get(by_key("media_player"))
            check(f"Sprachausgabe, Lautsprecher-Status {mp.state if mp else None}", mp is not None and mp.state not in ("unavailable", "unknown"))
        if by_key("motion"):
            st = state("motion")
            check(f"Bewegungsmelder meldet ({st})", st in ("on", "off"))
        if by_key("sound_level"):
            ok = await wait_for(lambda: state("sound_level") not in (None, "unknown", "unavailable"), 40)
            check(f"Geräuschpegel ({state('sound_level')} dB)", ok)

        if EMU:
            # Akkuschutz Ende zu Ende: Gerät meldet Ladewunsch und schaltet die "Steckdose" in HA
            await hass.services.async_call("text", "set_value", {"entity_id": by_key("charge_plug_entity"), "value": "input_boolean.steckdose"}, blocking=True)
            await hass.services.async_call("number", "set_value", {"entity_id": upper, "value": 80}, blocking=True)
            emu("power", "ac", "off")
            emu("power", "status", "discharging")
            emu("power", "capacity", "15")
            ok = await wait_for(lambda: state("charge_request") == "on", 90)
            check(f"Akku 15 %: Ladewunsch an ({state('charge_request')}, {state('charge_reason')})", ok)
            ok = await wait_for(lambda: hass.states.get("input_boolean.steckdose").state == "on", 90)
            check(f"Gerät schaltet Steckdose an ({hass.states.get('input_boolean.steckdose').state})", ok)
            emu("power", "ac", "on")
            emu("power", "status", "charging")
            emu("power", "capacity", "85")
            ok = await wait_for(lambda: state("charge_request") == "off", 90)
            check(f"Akku 85 %: Ladewunsch aus ({state('charge_request')}, {state('charge_reason')})", ok)
            ok = await wait_for(lambda: hass.states.get("input_boolean.steckdose").state == "off", 90)
            check(f"Gerät schaltet Steckdose aus ({hass.states.get('input_boolean.steckdose').state})", ok)
            emu("power", "capacity", "50")

            if by_key("illuminance"):
                emu("sensor", "set", "light", "432")
                ok = await wait_for(lambda: (state("illuminance") or "").startswith("432"), 60)
                check(f"Lichtsensor ({state('illuminance')} lx)", ok)

        if os.environ.get("DASHBOARD_URL") and by_key("dashboard_url"):
            # Dashboard im WebView des Geräts laden und ein Bildschirmfoto ablegen
            await hass.services.async_call("select", "select_option", {"entity_id": by_key("display_mode"), "option": "web"}, blocking=True)
            await hass.services.async_call("text", "set_value", {"entity_id": by_key("dashboard_url"), "value": os.environ["DASHBOARD_URL"]}, blocking=True)
            await settle(float(os.environ.get("DASHBOARD_WAIT", "60")))
            shot = os.environ.get("SCREENSHOT")
            if shot and EMU:
                subprocess.run([ADB, "-s", EMU, "shell", "screencap", "-p", "/data/local/tmp/dash.png"], timeout=120)
                subprocess.run([ADB, "-s", EMU, "pull", "/data/local/tmp/dash.png", shot], timeout=120)
            check(f"Dashboard-URL gesetzt ({state('dashboard_url')})", state("dashboard_url") == os.environ["DASHBOARD_URL"])

        r = await hass.config_entries.flow.async_init("phone_revive", context={"source": "user"})
        await hass.config_entries.flow.async_configure(r["flow_id"], {})
        await settle(3)
        fleet = hass.states.get("sensor.phone_revive_gerate")
        check(f"Flotte erkennt das Gerät ({fleet.state if fleet else None}: {dict(fleet.attributes) if fleet else ''})", fleet is not None and fleet.state == "1")
    finally:
        await hass.async_stop()
    print("Alles OK" if not fails else f"{len(fails)} Fehler: {fails}")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
