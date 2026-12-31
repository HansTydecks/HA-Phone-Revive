"""Werkzeuge für HA und ein lokales Sprachmodell gegen ein echtes HA und den Demo-Satelliten.

Prüft die Dienste der Integration (popup, durchsage, bildschirm, sms_senden, sprachnachricht_aufnehmen),
die Skript-Blueprints (als LLM-Werkzeuge freigegeben) und die Automations-Blueprints
(Geräusch, Klingel, Barcode, Sprachnachricht). Was am Gerät ankommt, liest der Test aus der
Ausgabe der Demo ("ACTION <name> {…}").

    pip install -r tests/integration/requirements-ha.txt
    (cd android && ./gradlew :demo:installDist)
    python tests/integration/test_ha_tools.py [pfad/zum/demo]
"""
import asyncio
import base64
import logging
import os
import shutil
import subprocess
import sys
import tempfile
import threading

from homeassistant import bootstrap, runner
from homeassistant.helpers import area_registry as ar, device_registry as dr, entity_registry as er

logging.basicConfig(level=logging.ERROR)
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
DEMO = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "android/demo/build/install/demo/bin/demo")
PORT = 16056
HTTP = 18126
KEY = base64.b64encode(os.urandom(32)).decode()

SCRIPTS = """
hinweis:
  alias: Hinweis zeigen
  use_blueprint:
    path: phone_revive/hinweis_zeigen.yaml
    input: {standard_raum: Küche}
kamera:
  alias: Kamera zeigen
  use_blueprint:
    path: phone_revive/kamera_zeigen.yaml
    input: {standard_raum: Küche}
durchsage:
  alias: Durchsage
  use_blueprint:
    path: phone_revive/durchsage.yaml
bildschirm:
  alias: Bildschirm
  use_blueprint:
    path: phone_revive/bildschirm.yaml
sms:
  alias: SMS senden
  use_blueprint:
    path: phone_revive/sms_senden.yaml
    input: {nummer: "+491701234567"}
sprachnachricht:
  alias: Sprachnachricht aufnehmen
  use_blueprint:
    path: phone_revive/sprachnachricht_aufnehmen.yaml
"""

AUTOMATIONS = """
- id: geraeusch
  alias: Geräusch
  use_blueprint:
    path: phone_revive/geraeusch_melden.yaml
    input:
      arten: [glasbruch, rauchmelder]
      aktionen:
        - action: input_boolean.turn_on
          target: {entity_id: input_boolean.alarm}
- id: klingel
  alias: Klingel
  use_blueprint:
    path: phone_revive/klingel_popup.yaml
    input:
      klingel: input_boolean.klingel
      kamera: KAMERA
      durchsage: ""
      oeffnen:
        - action: input_boolean.turn_on
          target: {entity_id: input_boolean.tuer}
- id: barcode
  alias: Barcode
  use_blueprint:
    path: phone_revive/barcode_einkaufsliste.yaml
    input:
      liste: todo.shopping_list
      namen: {"4000400123456": Milch}
- id: sprachnachricht
  alias: Sprachnachricht
  use_blueprint:
    path: phone_revive/sprachnachricht_weiterleiten.yaml
    input:
      standard: [media_player.flurlautsprecher]
"""


async def main() -> int:
    sat = subprocess.Popen([DEMO, "--port", str(PORT), "--psk", KEY, "--voice"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    while True:
        line = sat.stdout.readline()
        if line.startswith("READY"):
            break
        if not line and sat.poll() is not None:
            raise SystemExit("Demo-Satellit startet nicht")
    actions: list[str] = []
    threading.Thread(target=lambda: [actions.append(l.strip()) for l in sat.stdout if l.startswith("ACTION")], daemon=True).start()

    cfg = tempfile.mkdtemp(prefix="ha-tools-")
    shutil.copytree(os.path.join(ROOT, "custom_components"), os.path.join(cfg, "custom_components"))
    for c in os.listdir(os.path.join(HERE, "ha_test_components")):
        shutil.copytree(os.path.join(HERE, "ha_test_components", c), os.path.join(cfg, "custom_components", c))
    for kind in ("automation", "script"):
        shutil.copytree(os.path.join(ROOT, "ha/blueprints", kind), os.path.join(cfg, "blueprints", kind))
    with open(os.path.join(cfg, "configuration.yaml"), "w") as f:
        f.write("homeassistant:\n  name: Test\n  latitude: 52.5\n  longitude: 13.4\n  elevation: 0\n"
                f"  unit_system: metric\n  time_zone: Europe/Berlin\n  language: de\n  country: DE\n  internal_url: http://127.0.0.1:{HTTP}\n"
                f"http:\n  server_port: {HTTP}\n"
                "stt:\n  - platform: fakestt\ntts:\n  - platform: demo\n    language: de\n"
                "assist_pipeline:\nconversation:\n"
                "media_player:\n  - platform: fakeplayer\n    name: Flurlautsprecher\n"
                "input_boolean:\n  alarm:\n  klingel:\n  tuer:\n"
                "script: !include scripts.yaml\nautomation: !include automations.yaml\n")
    with open(os.path.join(cfg, "scripts.yaml"), "w") as f:
        f.write(SCRIPTS)

    fails = []

    def check(name, cond):
        print(("OK   " if cond else "FAIL ") + name, flush=True)
        if not cond:
            fails.append(name)

    hass = None
    try:
        # Automationen erst schreiben, wenn die Kamera-Entity der Demo bekannt ist
        with open(os.path.join(cfg, "automations.yaml"), "w") as f:
            f.write("[]\n")
        hass = await bootstrap.async_setup_hass(runner.RuntimeConfig(config_dir=cfg, safe_mode=False, skip_pip=True))
        await hass.async_start()
        await hass.async_block_till_done()

        async def wait_for(pred, timeout=30):
            for _ in range(timeout * 4):
                if pred():
                    return True
                await asyncio.sleep(0.25)
            return pred()

        async def action_seen(name, needle, timeout=15):
            ok = await wait_for(lambda: any(a.startswith(f"ACTION {name} ") and needle in a for a in actions), timeout)
            return ok, next((a for a in reversed(actions) if a.startswith(f"ACTION {name} ")), "-")

        from homeassistant.components.assist_pipeline.pipeline import KEY_ASSIST_PIPELINE, async_create_default_pipeline
        pipeline = await async_create_default_pipeline(hass, stt_engine_id="fakestt", tts_engine_id="demo", pipeline_name="Test")
        hass.data[KEY_ASSIST_PIPELINE].pipeline_store.async_set_preferred_item(pipeline.id)

        r = await hass.config_entries.flow.async_init("esphome", context={"source": "user"}, data={"host": "127.0.0.1", "port": PORT})
        r = await hass.config_entries.flow.async_configure(r["flow_id"], {"noise_psk": KEY})
        check("Demo-Satellit in HA", r.get("type") == "create_entry")
        entry = hass.config_entries.async_entries("esphome")[0]
        hass.config_entries.async_update_entry(entry, options={**entry.options, "allow_service_calls": True})
        r = await hass.config_entries.flow.async_init("phone_revive", context={"source": "user"})
        await hass.config_entries.flow.async_configure(r["flow_id"], {})
        r = await hass.config_entries.flow.async_init("shopping_list", context={"source": "user"})
        if r.get("type") == "form":
            await hass.config_entries.flow.async_configure(r["flow_id"], {})
        await hass.async_block_till_done()
        ok = await wait_for(lambda: hass.services.has_service("esphome", "demo_satellit_popup"), 60)
        check("Aktion esphome.demo_satellit_popup vorhanden", ok)

        # Gerät in den Bereich Küche
        area = ar.async_get(hass).async_create("Küche", aliases={"Kueche"})
        dev = next(d for d in dr.async_get(hass).devices.values() if any(e.domain == "esphome" for e in [hass.config_entries.async_get_entry(i) for i in d.config_entries] if e))
        dr.async_get(hass).async_update_device(dev.id, area_id=area.id)
        ent_reg = er.async_get(hass)
        camera = next(e.entity_id for e in ent_reg.entities.values() if e.platform == "esphome" and e.domain == "camera")
        screen = next(e.entity_id for e in ent_reg.entities.values() if e.platform == "esphome" and e.domain == "light")

        # --- Dienste ---
        resp = await hass.services.async_call("phone_revive", "popup", {"raum": "küche", "text": "Hallo"}, blocking=True, return_response=True)
        ok, last = await action_seen("popup", "text=Hallo")
        check(f"Popup im Raum Küche ({resp})", ok and resp.get("erreicht") == ["Demo Satellit"])
        try:
            await hass.services.async_call("phone_revive", "popup", {"raum": "Dachboden", "text": "x"}, blocking=True, return_response=True)
            check("Unbekannter Raum wird gemeldet", False)
        except Exception as e:  # noqa: BLE001
            check(f"Unbekannter Raum wird gemeldet ({e})", "Küche" in str(e))

        # --- Skripte (Werkzeuge) ---
        await hass.services.async_call("script", "hinweis", {"text": "Essen ist fertig", "raum": "in der Küche"}, blocking=True, return_response=True)
        ok, last = await action_seen("popup", "text=Essen ist fertig")
        check(f"Skript „Hinweis zeigen“ ({last[:90]})", ok)
        await hass.services.async_call("script", "kamera", {"kamera": camera}, blocking=True, return_response=True)
        ok, last = await action_seen("popup", "/api/camera_proxy/" + camera)
        check(f"Skript „Kamera zeigen“: Bild über HA im Heimnetz", ok and f"bild_url=http://127.0.0.1:{HTTP}/api/camera_proxy/" in last and "token=" in last)
        await hass.services.async_call("script", "bildschirm", {"an": False, "raum": "Küche"}, blocking=True, return_response=True)
        ok = await wait_for(lambda: hass.states.get(screen).state == "off", 15)
        check("Skript „Bildschirm“ schaltet aus", ok)
        await hass.services.async_call("script", "bildschirm", {"an": True, "helligkeit": 40}, blocking=True, return_response=True)
        ok = await wait_for(lambda: hass.states.get(screen).state == "on", 15)
        check("Skript „Bildschirm“ schaltet ein", ok)
        await hass.services.async_call("script", "sms", {"text": "Waschmaschine fertig"}, blocking=True, return_response=True)
        ok, last = await action_seen("sms_senden", "Waschmaschine fertig")
        check(f"Skript „SMS senden“ ({last[:80]})", ok and "+491701234567" in last)
        await hass.services.async_call("script", "sprachnachricht", {"ziel": "Kinderzimmer", "raum": "Küche"}, blocking=True, return_response=True)
        ok, last = await action_seen("sprachnachricht", "ziel=Kinderzimmer")
        check("Skript „Sprachnachricht aufnehmen“", ok)
        announce = next((e.entity_id for e in ent_reg.entities.values() if e.platform == "esphome" and e.unique_id.endswith("-announce_text")), None)
        await asyncio.wait_for(hass.services.async_call("script", "durchsage", {"nachricht": "Zähne putzen", "raum": "Küche"}, blocking=True, return_response=True), 90)
        ok = await wait_for(lambda: (hass.states.get(announce).state if announce else "").startswith("Zähne putzen"), 30)
        check("Skript „Durchsage“ kommt am Satelliten an", ok)

        # --- Als Werkzeuge für ein Sprachmodell ---
        from homeassistant.components.homeassistant.exposed_entities import async_expose_entity
        from homeassistant.helpers import llm
        for s in ("hinweis", "kamera", "durchsage", "bildschirm"):
            async_expose_entity(hass, "conversation", f"script.{s}", True)
        ctx = llm.LLMContext(platform="test", context=None, language="de", assistant="conversation", device_id=None)
        api = await llm.async_get_api(hass, "assist", ctx)
        tool = next((t for t in api.tools if t.name == "hinweis"), None)
        params = list(tool.parameters.schema) if tool else []
        check(f"Skript ist LLM-Werkzeug mit Feldern ({[str(p) for p in params]})", tool is not None and {"text", "raum"} <= {str(p) for p in params})
        check(f"Werkzeug hat eine Beschreibung für das Modell ({(tool.description or '')[:60] if tool else ''})", bool(tool and tool.description))

        # --- Automations-Blueprints ---
        todo = next((s.entity_id for s in hass.states.async_all("todo")), "todo.shopping_list")

        def write_automations():
            with open(os.path.join(cfg, "automations.yaml"), "w") as f:
                f.write(AUTOMATIONS.replace("KAMERA", camera).replace("todo.shopping_list", todo))
        await hass.async_add_executor_job(write_automations)
        await hass.services.async_call("automation", "reload", {}, blocking=True)
        await hass.async_block_till_done()
        n = len([s for s in hass.states.async_all("automation") if s.state == "on"])
        check(f"Automations-Blueprints geladen ({n}/4)", n == 4)

        hass.bus.async_fire("esphome.phone_revive_sound", {"device_id": dev.id, "device": "demo-satellit", "type": "glasbruch", "label": "Glasbruch", "score": "0.8"})
        ok, last = await action_seen("popup", "Glasbruch erkannt: Küche")
        check("Geräusch: Hinweis auf den Displays", ok)
        ok = await wait_for(lambda: hass.states.get("input_boolean.alarm").state == "on", 10)
        check("Geräusch: eigene Aktion ausgeführt", ok)
        hass.bus.async_fire("esphome.phone_revive_sound", {"device_id": dev.id, "device": "demo-satellit", "type": "hund", "label": "Hund bellt", "score": "0.8"})
        await asyncio.sleep(2)
        check("Geräusch: nicht gewählte Art ignoriert", not any("Hund bellt" in a for a in actions))

        await hass.services.async_call("input_boolean", "turn_on", {"entity_id": "input_boolean.klingel"}, blocking=True)
        ok, last = await action_seen("popup", "id=klingel")
        check("Klingel: Popup mit Kamerabild", ok and "camera_proxy" in last and "Öffnen" in last)
        await asyncio.sleep(1)  # die Automation wartet jetzt auf die Antwort
        hass.bus.async_fire("esphome.phone_revive_popup", {"device_id": dev.id, "id": "klingel", "button": "Öffnen", "answered": "true"})
        ok = await wait_for(lambda: hass.states.get("input_boolean.tuer").state == "on", 10)
        check("Klingel: „Öffnen“ führt die Aktion aus", ok)

        hass.bus.async_fire("esphome.phone_revive_barcode", {"device_id": dev.id, "device": "demo-satellit", "code": "4000400123456", "format": "EAN_13", "type": "produkt"})
        ok, last = await action_seen("popup", "Milch hinzugefügt")
        items = await hass.services.async_call("todo", "get_items", {"entity_id": todo}, blocking=True, return_response=True)
        names = [i["summary"] for i in items.get(todo, {}).get("items", [])]
        check(f"Barcode auf der Einkaufsliste ({names})", "Milch" in names and ok)

        hass.bus.async_fire("esphome.phone_revive_voice_message", {"device_id": dev.id, "device": "demo-satellit", "url": "http://127.0.0.1:6055/v/x.wav", "seconds": "3", "target": "Küche"})
        ok, last = await action_seen("popup", "titel=Sprachnachricht")
        check("Sprachnachricht: Hinweis im Zielraum", ok)
        ok = await wait_for(lambda: (hass.states.get("media_player.flurlautsprecher").attributes.get("media_content_id") or "").endswith("/v/x.wav"), 10)
        check("Sprachnachricht: wird abgespielt (ohne Lautsprecher im Zielraum: Standard)", ok)
    finally:
        if hass:
            await hass.async_stop()
        sat.terminate()
        await asyncio.get_running_loop().run_in_executor(None, lambda: shutil.rmtree(cfg, ignore_errors=True))
    print("ALLE OK" if not fails else f"{len(fails)} FEHLER: {fails}")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
