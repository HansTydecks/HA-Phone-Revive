"""Root-Laden im Emulator: echte App, echter `su`-Aufruf, nachgebauter Kernel-Ladeschalter.

Emulatoren haben weder App-Root noch einen Ladeschalter. Dieser Test baut beides nach:
- ein Test-`su` (tests/integration/emulator/su.sh, nur für den Emulator!) nach /system/xbin/su,
  das Befehle an einen Root-Daemon weiterreicht, wie es Magisk tut,
- den Schalter /sys/kernel/debug/google_charger/chg_suspend auf einem tmpfs,
- dieses Skript spielt den Kernel: steht im Schalter „1“, zieht es im Emulator das Netzteil.

Geprüft wird: Die App erkennt Root, findet den Schalter per „Root-Ladeschalter suchen“, und die
Akku-Regel schaltet über ihn (über 80 % aus, unter 20 % wieder an).

    emulator -avd <AVD ohne Google-Dienste, z. B. Android 7> -writable-system ...
    python tests/integration/test_root_charge.py <emulator-serial> <schlüssel>
"""
import asyncio
import os
import subprocess
import sys
import threading
import time

from aioesphomeapi import APIClient, ButtonInfo

SER, KEY = sys.argv[1], sys.argv[2]
SU = os.path.join(os.path.dirname(os.path.abspath(__file__)), "emulator", "su.sh")
ADB = os.path.join(os.environ.get("ANDROID_HOME", "/opt/android-sdk"), "platform-tools", "adb")
SWITCH = "/sys/kernel/debug/google_charger/chg_suspend"


def adb(*a, check=False):
    r = subprocess.run([ADB, "-s", SER, *a], capture_output=True, text=True, timeout=120)
    if check and r.returncode:
        raise SystemExit(f"adb {a}: {r.stdout}{r.stderr}")
    return r.stdout.strip()


def setup():
    adb("root"); time.sleep(5); adb("wait-for-device")
    print(adb("remount"))
    adb("push", SU, "/system/xbin/su", check=True)
    adb("shell", "chown root:root /system/xbin/su; chmod 755 /system/xbin/su; setenforce 0")
    adb("shell", "mountpoint -q /sys/kernel/debug && umount /sys/kernel/debug; mount -t tmpfs tmpfs /sys/kernel/debug; "
                 f"mkdir -p /sys/kernel/debug/google_charger; echo 0 > {SWITCH}; chmod 644 {SWITCH}")
    adb("emu", "power", "ac", "on"); adb("emu", "power", "status", "charging"); adb("emu", "power", "capacity", "50")
    # Nach remount stürzt Zygote mit „Unable to reopen whitelisted descriptors“ ab: Framework neu starten
    adb("shell", "stop; sleep 2; start")
    for _ in range(60):
        time.sleep(10)
        if "package:" in adb("shell", "pm path de.phonerevive.app") and adb("shell", "pidof system_server"):
            break
    time.sleep(60)
    start_daemon()


def start_daemon():
    # getrennte Aufrufe: sonst trifft pkill seine eigene Kommandozeile
    adb("shell", "pkill -f 'nc -s 127.0.0.1 -p 471[1]'")
    adb("shell", "nohup setsid toybox nc -s 127.0.0.1 -p 4711 -L /system/bin/sh >/dev/null 2>&1 </dev/null &")
    time.sleep(2)
    print("       su als Shell: " + adb("shell", "su -c id"))


stop = threading.Event()
log = []


def kernel():
    """Nachgebauter Kernel: Schalter auf 1 → Netzteil getrennt."""
    plugged = True
    while not stop.is_set():
        v = adb("shell", f"cat {SWITCH}")
        want = v != "1"
        if want != plugged:
            adb("emu", "power", "ac", "on" if want else "off")
            adb("emu", "power", "status", "charging" if want else "discharging")
            plugged = want
            log.append((time.strftime("%H:%M:%S"), v))
            print(f"       Kernel: Schalter={v} → Netzteil {'an' if want else 'getrennt'}", flush=True)
        time.sleep(1)


async def main() -> int:
    setup()
    adb("forward", "tcp:16057", "tcp:6053")
    # App neu starten, damit sie Root neu prüft
    adb("shell", "am force-stop de.phonerevive.app")
    adb("shell", "am start -n de.phonerevive.app/.kiosk.KioskActivity")
    adb("shell", "am startservice -n de.phonerevive.app/.SatelliteService")
    threading.Thread(target=kernel, daemon=True).start()
    fails = []

    def check(name, cond):
        print(("OK   " if cond else "FAIL ") + name, flush=True)
        if not cond:
            fails.append(name)

    c = None
    for _ in range(40):
        await asyncio.sleep(5)
        adb("forward", "tcp:16057", "tcp:6053")
        try:
            c = APIClient("127.0.0.1", 16057, None, noise_psk=KEY)
            await c.connect(login=True)
            break
        except Exception:
            c = None
    if c is None:
        raise SystemExit("App nicht erreichbar")
    ents, _ = await c.list_entities_services()
    by_id = {e.object_id: e for e in ents}
    states = {}
    c.subscribe_states(lambda s: states.__setitem__(next((o for o, e in by_id.items() if e.key == s.key), None), getattr(s, "state", None)))
    await asyncio.sleep(5)
    check(f"App hat Root erkannt (Button „Root-Ladeschalter suchen“ vorhanden)", "charge_detect_root" in by_id)
    if "charge_detect_root" not in by_id:
        stop.set(); await c.disconnect(); print(f"{len(fails)} Fehler"); return 1
    c.button_command(by_id["charge_detect_root"].key)
    for _ in range(60):
        await asyncio.sleep(1)
        if "root" in str(states.get("charge_method", "")).lower() or "chg_suspend" in str(states.get("charge_method", "")):
            break
    check(f"Schalter gefunden, Lademethode „{states.get('charge_method')}“", "chg_suspend" in str(states.get("charge_method", "")) or "root" in str(states.get("charge_method", "")).lower())
    check("Erkennung hat geschaltet und wieder freigegeben", len(log) >= 2 and adb("shell", f"cat {SWITCH}") == "0")

    adb("emu", "power", "capacity", "85")
    for _ in range(90):
        await asyncio.sleep(1)
        if adb("shell", f"cat {SWITCH}") == "1":
            break
    check(f"85 %: App hat das Laden per Root gestoppt (Schalter={adb('shell', f'cat {SWITCH}')})", adb("shell", f"cat {SWITCH}") == "1")
    await asyncio.sleep(5)
    check(f"Ladewunsch aus ({states.get('charge_request')})", states.get("charge_request") is False)

    adb("emu", "power", "capacity", "15")
    for _ in range(90):
        await asyncio.sleep(1)
        if adb("shell", f"cat {SWITCH}") == "0":
            break
    check(f"15 %: App hat das Laden per Root wieder erlaubt (Schalter={adb('shell', f'cat {SWITCH}')})", adb("shell", f"cat {SWITCH}") == "0")
    await asyncio.sleep(5)
    check(f"Ladewunsch an ({states.get('charge_request')})", states.get("charge_request") is True)
    stop.set()
    await c.disconnect()
    adb("emu", "power", "ac", "on"); adb("emu", "power", "capacity", "50")
    print("Alles OK" if not fails else f"{len(fails)} Fehler: {fails}")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
