"""Sprachassistent Ende zu Ende: Demo-Satellit (gleicher Core wie die App) gegen eine echte
Assist-Pipeline in Home Assistant: Audio → Spracherkennung → Absicht (schaltet eine Entity) →
Sprachausgabe → URL zurück an den Satelliten. Dazu Durchsagen (assist_satellite.announce).

    python tests/integration/test_voice.py [pfad/zum/demo]
    python tests/integration/test_voice.py --device <host> <port> <schlüssel> [http://<ha-adresse-vom-gerät>:18125]
"""
import asyncio
import base64
import logging
import os
import shutil
import subprocess
import sys
import tempfile

from homeassistant import bootstrap, runner
from homeassistant.helpers import entity_registry as er

logging.basicConfig(level=logging.ERROR)
HERE = os.path.dirname(os.path.abspath(__file__))
DEVICE = len(sys.argv) > 1 and sys.argv[1] == "--device"
if DEVICE:
    HOST, PORT, KEY = sys.argv[2], int(sys.argv[3]), sys.argv[4]
    INTERNAL_URL = sys.argv[5] if len(sys.argv) > 5 else None
else:
    DEMO = sys.argv[1] if len(sys.argv) > 1 else "android/demo/build/install/demo/bin/demo"
    HOST, PORT, KEY, INTERNAL_URL = "127.0.0.1", 16055, base64.b64encode(os.urandom(32)).decode(), None


async def main() -> int:
    proc = None if DEVICE else subprocess.Popen([DEMO, "--port", str(PORT), "--psk", KEY, "--voice"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    while proc:
        line = proc.stdout.readline()
        if line.startswith("READY"):
            break
        if not line and proc.poll() is not None:
            raise SystemExit("Demo-Satellit startet nicht")
    cfg = tempfile.mkdtemp(prefix="ha-voice-")
    shutil.copytree(os.path.join(HERE, "ha_test_components"), os.path.join(cfg, "custom_components"))
    with open(os.path.join(cfg, "configuration.yaml"), "w") as f:
        f.write("homeassistant:\n  name: Test\n  latitude: 52.5\n  longitude: 13.4\n  elevation: 0\n"
                "  unit_system: metric\n  time_zone: Europe/Berlin\n  language: de\n  country: DE\n"
                + (f"  internal_url: {INTERNAL_URL}\n" if INTERNAL_URL else "") +
                "http:\n  server_port: 18125\n"
                "input_boolean:\n  testlicht:\n    name: Testlicht\n    initial: false\n"
                "stt:\n  - platform: fakestt\ntts:\n  - platform: demo\n    language: de\n"
                "assist_pipeline:\nconversation:\n")
    hass = await bootstrap.async_setup_hass(runner.RuntimeConfig(config_dir=cfg, safe_mode=False, skip_pip=True))
    await hass.async_start()
    await hass.async_block_till_done()
    fails = []

    def check(name, cond):
        print(("OK   " if cond else "FAIL ") + name, flush=True)
        if not cond:
            fails.append(name)

    async def wait_for(pred, timeout=30):
        for _ in range(timeout * 2):
            if pred():
                return True
            await asyncio.sleep(0.5)
            await hass.async_block_till_done()
        return pred()

    try:
        from homeassistant.components.assist_pipeline.pipeline import KEY_ASSIST_PIPELINE, async_create_default_pipeline
        pipeline = await async_create_default_pipeline(hass, stt_engine_id="fakestt", tts_engine_id="demo", pipeline_name="Test")
        check(f"Assist-Pipeline angelegt ({pipeline.language if pipeline else None})", pipeline is not None)
        hass.data[KEY_ASSIST_PIPELINE].pipeline_store.async_set_preferred_item(pipeline.id)
        # Sprachbefehle dürfen nur freigegebene Entities schalten
        from homeassistant.components.homeassistant.exposed_entities import async_expose_entity
        async_expose_entity(hass, "conversation", "input_boolean.testlicht", True)

        r = await hass.config_entries.flow.async_init("esphome", context={"source": "user"}, data={"host": HOST, "port": PORT})
        r = await hass.config_entries.flow.async_configure(r["flow_id"], {"noise_psk": KEY})
        check("Satellit hinzugefügt", r.get("type") == "create_entry")
        reg = er.async_get(hass)

        def eid(key, domain=None):
            return next((e.entity_id for e in reg.entities.values() if e.platform == "esphome"
                         and (e.unique_id.endswith("-" + key) or (domain and e.domain == domain))), None)

        def st(key):
            e = eid(key)
            s = hass.states.get(e) if e else None
            return s.state if s else None

        entry = hass.config_entries.async_entries("esphome")[0]
        hass.config_entries.async_update_entry(entry, options={**entry.options, "allow_service_calls": True})
        await wait_for(lambda: eid("assist_start") is not None and st("assist_text") is not None, 60)
        sat = next((e.entity_id for e in reg.entities.values() if e.platform == "esphome" and e.domain == "assist_satellite"), None)
        check(f"Assist-Satellit in HA ({sat})", sat is not None)

        await hass.services.async_call("button", "press", {"entity_id": eid("assist_start")}, blocking=True)
        ok = await wait_for(lambda: hass.states.get("input_boolean.testlicht").state == "on", 90)
        check(f"Erkannt: „{st('assist_text')}“", st("assist_text") == "Schalte Testlicht ein")
        check(f"Audio vom Satelliten bei der Spracherkennung ({hass.data.get('fakestt_bytes')} Bytes)", (hass.data.get("fakestt_bytes") or 0) > 16000)
        check(f"Absicht ausgeführt: input_boolean.testlicht = {hass.states.get('input_boolean.testlicht').state}", ok)
        await wait_for(lambda: st("assist_response") not in (None, "", "unknown"), 60)
        if eid("assist_tts_url"):
            check(f"Antwort „{st('assist_response')}“, Audio-URL {st('assist_tts_url')}", bool(st("assist_response")) and (st("assist_tts_url") or "").startswith(("/", "http")))
            check(f"Ereignisfolge {st('voice_events')}", (st("voice_events") or "").startswith("1,") and (st("voice_events") or "").endswith(",2"))
        else:
            check(f"Antwort am Gerät „{st('assist_response')}“", st("assist_response") == "Testlicht eingeschaltet")

        t0 = asyncio.get_running_loop().time()
        # blocking: HA wartet, bis der Satellit „Durchsage fertig“ meldet
        await asyncio.wait_for(hass.services.async_call("assist_satellite", "announce", {"entity_id": sat, "message": "Die Waschmaschine ist fertig"}, blocking=True), 120)
        dt = asyncio.get_running_loop().time() - t0
        if eid("announce_text"):
            ok = await wait_for(lambda: (st("announce_text") or "").startswith("Die Waschmaschine ist fertig"), 30)
            check(f"Durchsage angekommen ({st('announce_text')})", ok)
        else:
            check(f"Durchsage abgespielt und vom Gerät als fertig gemeldet ({dt:.1f} s)", True)

        # Rückfrage: ein Tastendruck, zwei Spracherkennungen (das Gerät hört nach der Frage von selbst wieder zu)
        # Eigene Pipeline mit einem Agenten, der zurückfragt (wie ein LLM): Antwort endet mit „?“
        r = await hass.config_entries.flow.async_init("fakeagent", context={"source": "user"})
        await hass.async_block_till_done()
        agent = next(e.entity_id for e in reg.entities.values() if e.platform == "fakeagent")
        ask = await async_create_default_pipeline(hass, stt_engine_id="fakestt", tts_engine_id="demo", pipeline_name="Rückfrage")
        ask = await hass.data[KEY_ASSIST_PIPELINE].pipeline_store.async_update_item(ask.id, {k: v for k, v in {**ask.to_json(), "conversation_engine": agent}.items() if k != "id"})
        hass.data[KEY_ASSIST_PIPELINE].pipeline_store.async_set_preferred_item(ask.id)
        runs = hass.data.get("fakestt_runs", 0)
        hass.data["fakestt_queue"] = ["Frag mich was", "Das Testlicht"]
        await hass.services.async_call("button", "press", {"entity_id": eid("assist_start")}, blocking=True)
        ok = await wait_for(lambda: hass.data.get("fakestt_runs", 0) >= runs + 2, 90)
        check(f"Rückfrage „{st('assist_response')}“: Gerät hört von selbst weiter ({hass.data.get('fakestt_runs', 0) - runs} Erkennungen)", ok)
        await asyncio.sleep(3)

        # Sprach-Timer: HA schickt Start und Ablauf an den Satelliten
        from homeassistant.helpers import device_registry as dr, intent
        dev = next(d for d in dr.async_get(hass).devices.values() if entry.entry_id in d.config_entries)
        await intent.async_handle(hass, "test", intent.INTENT_START_TIMER, {"seconds": {"value": 4}, "name": {"value": "Nudeln"}},
                                  device_id=dev.id, language="de")
        ok = await wait_for(lambda: "Nudeln" in (st("timers") or ""), 20)
        check(f"Timer angekommen ({st('timers')})", ok)
        ok = await wait_for(lambda: "klingelt" in (st("timers") or "") or (st("timers") or "").startswith("3|"), 30)
        check(f"Timer abgelaufen ({st('timers')})", ok)
        if eid("alarm_stop"):
            await hass.services.async_call("button", "press", {"entity_id": eid("alarm_stop")}, blocking=True)
            ok = await wait_for(lambda: st("timers") == "keine", 20)
            check(f"Klingeln gestoppt ({st('timers')})", ok)
    finally:
        await hass.async_stop()
        if proc:
            proc.kill()
    print("Alles OK" if not fails else f"{len(fails)} Fehler: {fails}")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
