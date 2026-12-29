"""Bluetooth-Proxy Ende zu Ende: HA nutzt den Satelliten als Bluetooth-Scanner und sieht einen
(simulierten oder echten) BLE-Sensor.

    python tests/integration/test_ble.py [pfad/zum/demo]
    python tests/integration/test_ble.py --device <host> <port> <schlüssel>
"""
import asyncio
import base64
import logging
import os
import subprocess
import sys
import tempfile

from homeassistant import bootstrap, runner

logging.basicConfig(level=logging.ERROR)
DEVICE = len(sys.argv) > 1 and sys.argv[1] == "--device"
if DEVICE:
    HOST, PORT, KEY = sys.argv[2], int(sys.argv[3]), sys.argv[4]
else:
    DEMO = sys.argv[1] if len(sys.argv) > 1 else "android/demo/build/install/demo/bin/demo"
    HOST, PORT, KEY = "127.0.0.1", 16056, base64.b64encode(os.urandom(32)).decode()


async def main() -> int:
    proc = None
    if not DEVICE:
        proc = subprocess.Popen([DEMO, "--port", str(PORT), "--psk", KEY, "--ble"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        while True:
            line = proc.stdout.readline()
            if line.startswith("READY"):
                break
            if not line and proc.poll() is not None:
                raise SystemExit("Demo-Satellit startet nicht")
    cfg = tempfile.mkdtemp(prefix="ha-ble-")
    with open(os.path.join(cfg, "configuration.yaml"), "w") as f:
        f.write("homeassistant:\n  name: Test\n  latitude: 52.5\n  longitude: 13.4\n  elevation: 0\n"
                "  unit_system: metric\n  time_zone: Europe/Berlin\nhttp:\n  server_port: 18126\n")
    hass = await bootstrap.async_setup_hass(runner.RuntimeConfig(config_dir=cfg, safe_mode=False, skip_pip=True))
    await hass.async_start()
    await hass.async_block_till_done()
    fails = []

    def check(name, cond):
        print(("OK   " if cond else "FAIL ") + name, flush=True)
        if not cond:
            fails.append(name)

    try:
        from homeassistant.components import bluetooth
        r = await hass.config_entries.flow.async_init("esphome", context={"source": "user"}, data={"host": HOST, "port": PORT})
        r = await hass.config_entries.flow.async_configure(r["flow_id"], {"noise_psk": KEY})
        check(f"Satellit hinzugefügt ({r.get('title')})", r.get("type") == "create_entry")
        count = 0
        for _ in range(60):
            await asyncio.sleep(1)
            count = bluetooth.async_scanner_count(hass, connectable=False)
            if count:
                break
        check(f"Satellit als Bluetooth-Scanner in HA ({count})", count >= 1)
        infos = []
        for _ in range(int(os.environ.get("BLE_WAIT", "60"))):
            await asyncio.sleep(1)
            infos = list(bluetooth.async_discovered_service_info(hass, connectable=False))
            if infos and (DEVICE or any(i.name == "PR-Testsensor" for i in infos)):
                break
        for i in infos[:10]:
            print(f"       {i.address} {i.name!r} rssi={i.rssi} source={i.source} hersteller={ {k: v.hex() for k, v in i.manufacturer_data.items()} }")
        if DEVICE:
            check(f"BLE-Geräte über den Satelliten gesehen ({len(infos)})", len(infos) >= 1)
        else:
            dev = next((i for i in infos if i.name == "PR-Testsensor"), None)
            check(f"Sensor gesehen: {dev.address if dev else None}, Herstellerdaten {dev.manufacturer_data if dev else None}",
                  dev is not None and dev.address == "AA:BB:CC:DD:EE:01" and dev.manufacturer_data.get(0x7FFE) == b"\x12\x34")
    finally:
        await hass.async_stop()
        if proc:
            proc.kill()
    print("Alles OK" if not fails else f"{len(fails)} Fehler: {fails}")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
