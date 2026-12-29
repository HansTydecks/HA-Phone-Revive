"""Lässt die Blueprints in einem echten Home-Assistant-Kern laufen.

    pip install -r tests/integration/requirements-ha.txt
    python tests/integration/test_blueprints.py
"""
import asyncio
import logging
import os
import shutil
import sys
import tempfile

from homeassistant import bootstrap, runner

logging.basicConfig(level=logging.ERROR)
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

CONFIG = """
homeassistant:
  name: Test
  latitude: 52.5
  longitude: 13.4
  elevation: 0
  unit_system: metric
  time_zone: Europe/Berlin
http:
  server_port: 18124
automation: !include automations.yaml
input_boolean:
  steckdose: {}
  wunsch_a: {}
  wunsch_b: {}
  rechnen_a: {}
  rechnen_b: {}
  rechnen_c: {}
  motion: {}
  screen: {}
input_number:
  ueberschuss: {min: -5000, max: 5000, step: 1, initial: 0}
template:
  - binary_sensor:
      - name: ladewunsch_a
        state: "{{ is_state('input_boolean.wunsch_a','on') }}"
      - name: ladewunsch_b
        state: "{{ is_state('input_boolean.wunsch_b','on') }}"
      - name: bewegung
        state: "{{ is_state('input_boolean.motion','on') }}"
  - sensor:
      - name: ueberschuss
        unit_of_measurement: W
        state: "{{ states('input_number.ueberschuss') }}"
light:
  - platform: template
    lights:
      panel:
        value_template: "{{ is_state('input_boolean.screen','on') }}"
        turn_on: {action: input_boolean.turn_on, target: {entity_id: input_boolean.screen}}
        turn_off: {action: input_boolean.turn_off, target: {entity_id: input_boolean.screen}}
        set_level: {action: input_boolean.turn_on, target: {entity_id: input_boolean.screen}}
switch:
  - platform: template
    switches:
"""
for n in "abc":
    CONFIG += f"""      {n}:
        value_template: "{{{{ is_state('input_boolean.rechnen_{n}','on') }}}}"
        turn_on: {{action: input_boolean.turn_on, target: {{entity_id: input_boolean.rechnen_{n}}}}}
        turn_off: {{action: input_boolean.turn_off, target: {{entity_id: input_boolean.rechnen_{n}}}}}
"""

AUTOMATIONS = """
- id: akku
  alias: akku
  use_blueprint:
    path: phone_revive/akku_20_80.yaml
    input:
      charge_requests: [binary_sensor.ladewunsch_a, binary_sensor.ladewunsch_b]
      plug: input_boolean.steckdose
- id: pv
  alias: pv
  use_blueprint:
    path: phone_revive/pv_rechnen.yaml
    input:
      surplus: sensor.ueberschuss
      devices: [switch.a, switch.b, switch.c]
      watts_per_device: 100
      start_watts: 300
      stop_watts: 100
      start_minutes: 0
      stop_minutes: 0
- id: bew
  alias: bew
  use_blueprint:
    path: phone_revive/bewegung_bildschirm.yaml
    input:
      motion: [binary_sensor.bewegung]
      screen: light.panel
      off_delay: 10
      only_dark: false
"""


async def main() -> int:
    cfg = tempfile.mkdtemp(prefix="ha-bp-")
    shutil.copytree(os.path.join(ROOT, "ha", "blueprints"), os.path.join(cfg, "blueprints"))
    with open(os.path.join(cfg, "configuration.yaml"), "w") as f:
        f.write(CONFIG)
    with open(os.path.join(cfg, "automations.yaml"), "w") as f:
        f.write(AUTOMATIONS)
    hass = await bootstrap.async_setup_hass(runner.RuntimeConfig(config_dir=cfg, safe_mode=False, skip_pip=True))
    await hass.async_start()
    await hass.async_block_till_done()
    for _ in range(30):
        autos = hass.states.async_all("automation")
        if len(autos) == 3 and all(a.state == "on" for a in autos):
            break
        await asyncio.sleep(1)
    fails = []

    def check(name, cond):
        print(("OK   " if cond else "FAIL ") + name, flush=True)
        if not cond:
            fails.append(name)

    def st(e):
        return hass.states.get(e).state

    async def call(domain, service, t=0.8, settle=True, **data):
        await hass.services.async_call(domain, service, data, blocking=True)
        await asyncio.sleep(t)
        if settle:  # nicht bei laufenden Wartezeiten (wait_for_trigger), sonst wartet das ewig
            await hass.async_block_till_done()

    def computing():
        return [e for e in ("switch.a", "switch.b", "switch.c") if st(e) == "on"]

    try:
        check("Blueprints geladen", all(a.state == "on" for a in hass.states.async_all("automation")))
        await call("input_boolean", "turn_on", entity_id="input_boolean.wunsch_a")
        check("Akku: Steckdose an bei Ladewunsch", st("input_boolean.steckdose") == "on")
        await call("input_boolean", "turn_on", entity_id="input_boolean.wunsch_b")
        await call("input_boolean", "turn_off", entity_id="input_boolean.wunsch_a")
        check("Akku: bleibt an, solange ein Gerät laden will", st("input_boolean.steckdose") == "on")
        await call("input_boolean", "turn_off", entity_id="input_boolean.wunsch_b")
        check("Akku: Steckdose aus ohne Ladewunsch", st("input_boolean.steckdose") == "off")

        await call("input_number", "set_value", entity_id="input_number.ueberschuss", value=450, t=1.5)
        check(f"PV 450 W: alle drei rechnen ({computing()})", len(computing()) == 3)
        await call("input_number", "set_value", entity_id="input_number.ueberschuss", value=50, t=1.5)
        check(f"PV 50 W: alle aus ({computing()})", computing() == [])
        await call("input_number", "set_value", entity_id="input_number.ueberschuss", value=320, t=1.5)
        check(f"PV 320 W: nach Priorität zwei Geräte ({computing()})", computing() == ["switch.a", "switch.b"])

        await call("input_boolean", "turn_on", t=1.5, settle=False, entity_id="input_boolean.motion")
        check("Bewegung: Bildschirm an", st("light.panel") == "on")
        await call("input_boolean", "turn_off", t=13, settle=False, entity_id="input_boolean.motion")
        check("Bewegung: Bildschirm nach Wartezeit aus", st("light.panel") == "off")
    finally:
        await hass.async_stop()
    print("\nAlles OK" if not fails else f"\n{len(fails)} Fehler")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
