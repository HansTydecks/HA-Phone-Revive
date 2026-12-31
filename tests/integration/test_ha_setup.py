"""Automatische Einbindung wie im Wizard, gegen einen echten Home-Assistant-Kern.

Legt einen HA-Benutzer an, startet den Demo-Satelliten (verschlüsselt) und lässt ihn sich mit
Benutzername und Passwort selbst einrichten: Login-Flow, ESPHome-Config-Flow mit Schlüssel,
Option „Aktionen erlauben“, Entity-Liste für die Auswahl, Abmelden. Prüft außerdem
phone_revive.publish_update (Updates im Heimnetz).

    python tests/integration/test_ha_setup.py [pfad/zum/demo]
"""
import asyncio
import base64
import json
import logging
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile

from homeassistant import bootstrap, runner

logging.basicConfig(level=logging.ERROR)
DEMO = sys.argv[1] if len(sys.argv) > 1 else "android/demo/build/install/demo/bin/demo"
PORT = 16054
HTTP = 18124
KEY = base64.b64encode(os.urandom(32)).decode()


async def main() -> int:
    sat = subprocess.Popen([DEMO, "--port", str(PORT), "--psk", KEY], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    while True:
        line = sat.stdout.readline()
        if line.startswith("READY"):
            break
        if not line and sat.poll() is not None:
            raise SystemExit("Demo-Satellit startet nicht")
    cfg = tempfile.mkdtemp(prefix="ha-setup-")
    root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    shutil.copytree(os.path.join(root, "custom_components"), os.path.join(cfg, "custom_components"))
    with open(os.path.join(cfg, "configuration.yaml"), "w") as f:
        f.write("homeassistant:\n  name: Test\n  latitude: 52.5\n  longitude: 13.4\n  elevation: 0\n"
                f"  unit_system: metric\n  time_zone: Europe/Berlin\n  internal_url: http://127.0.0.1:{HTTP}\n"
                f"http:\n  server_port: {HTTP}\n"
                "template:\n  - sensor:\n      - name: Netzeinspeisung\n        unit_of_measurement: W\n        device_class: power\n        state: '420'\n"
                "input_boolean:\n  demo:\n")
    hass = await bootstrap.async_setup_hass(runner.RuntimeConfig(config_dir=cfg, safe_mode=False, skip_pip=True))
    await hass.async_start()
    await hass.async_block_till_done()
    # Benutzer wie nach dem Onboarding
    provider = hass.auth.auth_providers[0]
    await provider.async_initialize()
    user = await hass.auth.async_create_user("Einrichter", group_ids=["system-admin"])
    provider.data.add_auth("einrichter", "geheim123")
    cred = await provider.async_get_or_create_credentials({"username": "einrichter"})
    await hass.auth.async_link_user(user, cred)
    await provider.data.async_save()

    fails = []

    def check(name, cond):
        print(("OK   " if cond else "FAIL ") + name, flush=True)
        if not cond:
            fails.append(name)

    async def run_setup(*extra):
        p = await asyncio.create_subprocess_exec(DEMO, "--ha-setup", f"http://127.0.0.1:{HTTP}", *extra,
                                                 stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
        out, _ = await p.communicate()
        lines = [l for l in out.decode().splitlines() if l.split(" ", 1)[0] in ("PROBE", "LOGIN", "SETUP", "ENTITIES", "PLUG", "POWER", "ERROR", "LOGOUT")]
        for l in lines:
            print("       " + l)
        return lines

    try:
        lines = await run_setup("--ha-user", "einrichter", "--ha-pass", "falsch", "--setup-port", str(PORT), "--psk", KEY)
        check("HA wird erkannt", "PROBE true" in lines)
        check("Falsches Passwort wird gemeldet", any(l.startswith("ERROR") and "falsch" in l for l in lines))

        lines = await run_setup("--ha-user", "einrichter", "--ha-pass", "geheim123", "--setup-port", str(PORT), "--psk", KEY, "--name", "Demo")
        await hass.async_block_till_done()
        check("Anmeldung klappt", "LOGIN ok" in lines)
        check("Gerät eingerichtet", any(l.startswith("SETUP true") for l in lines))
        entries = hass.config_entries.async_entries("esphome")
        check("ESPHome-Eintrag in HA", len(entries) == 1)
        check("Aktionen erlaubt", bool(entries and entries[0].options.get("allow_service_calls")))
        check("Entity-Liste gelesen", any(l.startswith("ENTITIES") and int(l.split()[1]) > 3 for l in lines))
        check("PV-Sensor vorgeschlagen", "POWER sensor.netzeinspeisung" in lines)
        await asyncio.sleep(1)
        tokens = [t for t in user.refresh_tokens.values()]
        check("Anmeldung danach widerrufen", len(tokens) == 0)

        lines = await run_setup("--ha-user", "einrichter", "--ha-pass", "geheim123", "--setup-port", str(PORT), "--psk", KEY, "--name", "Demo")
        await hass.async_block_till_done()
        check("Zweiter Lauf: schon eingerichtet ist kein Fehler", any(l.startswith("SETUP true") for l in lines))
        check("Kein doppelter Eintrag", len(hass.config_entries.async_entries("esphome")) == 1)

        # Updates im Heimnetz
        r = await hass.config_entries.flow.async_init("phone_revive", context={"source": "user"})
        await hass.config_entries.flow.async_configure(r["flow_id"], {})
        await hass.async_block_till_done()
        os.makedirs(os.path.join(cfg, "phone_revive"), exist_ok=True)
        apk = os.path.join(cfg, "phone_revive", "phonerevive-9.1.0.apk")
        with zipfile.ZipFile(apk, "w") as z:
            z.writestr("AndroidManifest.xml", "x")
        await hass.services.async_call("phone_revive", "publish_update", {"apk": "phone_revive/phonerevive-9.1.0.apk"}, blocking=True)
        desc = os.path.join(cfg, "www", "phone_revive", "update.json")
        check("update.json geschrieben", os.path.isfile(desc))
        if os.path.isfile(desc):
            d = json.load(open(desc))
            check(f"Version aus dem Dateinamen ({d.get('version')})", d.get("version") == "9.1.0")
            check("APK liegt im www-Ordner", os.path.isfile(os.path.join(cfg, "www", "phone_revive", d.get("apk", "-"))))
        await asyncio.sleep(1)
        await hass.async_block_till_done()
        url_ent = next((s for s in hass.states.async_all("text") if "update" in s.entity_id), None)
        check(f"Update-Quelle am Gerät gesetzt ({url_ent and url_ent.state})",
              bool(url_ent) and url_ent.state == f"http://127.0.0.1:{HTTP}/local/phone_revive/update.json")
        try:
            await hass.services.async_call("phone_revive", "publish_update", {"apk": "../../etc/passwd", "version": "1"}, blocking=True)
            check("Pfad außerhalb der Konfiguration abgelehnt", False)
        except Exception:
            check("Pfad außerhalb der Konfiguration abgelehnt", True)
    finally:
        await hass.async_stop()
        sat.terminate()
        shutil.rmtree(cfg, ignore_errors=True)
    print("ALLE OK" if not fails else f"{len(fails)} FEHLER: {fails}")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
