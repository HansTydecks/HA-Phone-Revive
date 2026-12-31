"""Integrationstest: der offizielle HA-Client (aioesphomeapi) gegen den Demo-Satelliten.

Aufruf:  python tests/integration/test_esphome_api.py <pfad/zu/core/bin/core>
"""
import asyncio
import base64
import os
import socket
import subprocess
import sys

from aioesphomeapi import APIClient
from aioesphomeapi.model import (
    BinarySensorInfo, ButtonInfo, CameraInfo, EventInfo, LightInfo, NumberInfo,
    SelectInfo, SensorInfo, SwitchInfo, TextInfo, TextSensorInfo, UserService,
)

CORE = sys.argv[1] if len(sys.argv) > 1 else "android/demo/build/install/demo/bin/demo"


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


async def run_case(psk: str | None) -> None:
    port = free_port()
    args = [CORE, "--port", str(port)]
    if psk:
        args += ["--psk", psk]
    proc = subprocess.Popen(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    try:
        while True:
            line = proc.stdout.readline()
            if not line:
                raise RuntimeError("Demo-Server beendet")
            if line.startswith("READY"):
                break
        client = APIClient("127.0.0.1", port, None, noise_psk=psk)
        await client.connect(login=True)
        info = await client.device_info()
        assert info.name == "demo-satellit", info
        assert info.mac_address == "02:00:00:00:00:01"
        entities, services = await client.list_entities_services()
        kinds = {type(e) for e in entities}
        for k in (SensorInfo, BinarySensorInfo, TextSensorInfo, SwitchInfo, NumberInfo,
                  SelectInfo, TextInfo, LightInfo, ButtonInfo, EventInfo, CameraInfo):
            assert k in kinds, f"{k.__name__} fehlt"
        ir = next((s for s in services if s.name == "send_ir"), None)
        assert ir is not None, services
        by_id = {e.object_id: e for e in entities}

        states: dict[int, object] = {}
        got = asyncio.Event()

        def on_state(s):
            states[s.key] = s
            got.set()

        client.subscribe_states(on_state)
        await asyncio.sleep(1.5)
        bat = states[by_id["battery_level"].key]
        assert 0 < bat.state <= 100, bat

        # Befehle
        client.switch_command(by_id["compute_allowed"].key, True)
        client.number_command(by_id["charge_upper"].key, 75)
        client.select_command(by_id["profile"].key, "camera")
        client.text_command(by_id["say"].key, "Hallo Welt")
        client.light_command(by_id["screen"].key, state=True, brightness=0.25)
        await asyncio.sleep(1.0)
        assert states[by_id["compute_allowed"].key].state is True
        assert abs(states[by_id["charge_upper"].key].state - 75) < 0.01
        assert states[by_id["profile"].key].state == "camera"
        assert states[by_id["say"].key].state == "Hallo Welt"
        assert abs(states[by_id["screen"].key].brightness - 0.25) < 0.01

        # Benutzeraktion
        await client.execute_service(ir, {"frequency": 38000, "pattern": "100,200"})
        await asyncio.sleep(0.8)
        assert states[by_id["say"].key].state == "IR 38000 100,200", states[by_id["say"].key]

        # Kamera
        img = asyncio.get_running_loop().create_future()
        client.subscribe_states(lambda s: (not img.done() and hasattr(s, "data") and s.data and img.set_result(s.data)))
        client.request_single_image()
        data = await asyncio.wait_for(img, 5)
        assert data[:2] == b"\xff\xd8", "kein JPEG"

        await client.disconnect()
        print(f"OK ({'Noise' if psk else 'Klartext'}): {len(entities)} Entities, {len(services)} Aktion(en)")
    finally:
        proc.terminate()
        proc.wait(5)


async def wrong_key() -> None:
    port = free_port()
    good = base64.b64encode(os.urandom(32)).decode()
    bad = base64.b64encode(os.urandom(32)).decode()
    proc = subprocess.Popen([CORE, "--port", str(port), "--psk", good], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    try:
        while not proc.stdout.readline().startswith("READY"):
            pass
        client = APIClient("127.0.0.1", port, None, noise_psk=bad)
        try:
            await client.connect(login=True)
        except Exception as e:  # erwartet: InvalidEncryptionKeyAPIError
            assert "encryption key" in str(e).lower() or "invalid" in str(e).lower(), e
            print("OK: falscher Schlüssel wird abgelehnt")
            return
        raise AssertionError("Falscher Schlüssel wurde akzeptiert")
    finally:
        proc.terminate()
        proc.wait(5)


async def main() -> None:
    await run_case(None)
    await run_case(base64.b64encode(os.urandom(32)).decode())
    await wrong_key()


asyncio.run(main())
