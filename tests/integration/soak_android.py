"""Dauerlauf: Verbindet sich immer wieder neu, fährt den Akku auf und ab (nur Emulator) und
protokolliert Speicher, Threads, Datei-Handles und Akkutemperatur der App als CSV.
Auf echten Geräten (ohne --emu) zeichnet es Akku und Temperatur über z. B. 48 Stunden auf.

    python tests/integration/soak_android.py <adb-serial> <schlüssel> <minuten> <ausgabe.csv> [--emu]
"""
import asyncio
import csv
import re
import subprocess
import sys
import time

from aioesphomeapi import APIClient

SER, KEY, MINUTES, OUT = sys.argv[1], sys.argv[2], float(sys.argv[3]), sys.argv[4]
EMU = "--emu" in sys.argv
ADB = "/opt/android-sdk/platform-tools/adb"
PKG = "de.phonerevive.app"


def adb(*a):
    return subprocess.run([ADB, "-s", SER, *a], capture_output=True, text=True, timeout=120).stdout.strip()


def sample():
    pid = adb("shell", f"pidof {PKG}").split()[0] if adb("shell", f"pidof {PKG}") else ""
    if not pid:
        return dict(pid="", pss_kb=0, threads=0, fds=0)
    mem = adb("shell", f"dumpsys meminfo {pid}")
    m = re.search(r"TOTAL\s+(\d+)", mem)
    threads = adb("shell", f"ls /proc/{pid}/task | wc -l")
    fds = adb("shell", f"su -c 'ls /proc/{pid}/fd | wc -l'") if EMU else adb("shell", f"ls /proc/{pid}/fd 2>/dev/null | wc -l")
    return dict(pid=pid, pss_kb=int(m.group(1)) if m else 0, threads=int(threads or 0), fds=int(fds or 0))


def battery():
    d = adb("shell", "dumpsys battery")
    g = lambda k: (re.search(rf"{k}: (-?\d+)", d) or [None, "0"])[1]
    return dict(level=int(g("level")), temp_c=int(g("temperature")) / 10, ac=("AC powered: true" in d))


async def one_session():
    adb("forward", "tcp:16058", "tcp:6053")
    c = APIClient("127.0.0.1", 16058, None, noise_psk=KEY)
    await c.connect(login=True)
    ents, _ = await c.list_entities_services()
    got = []
    c.subscribe_states(lambda s: got.append(s))
    await asyncio.sleep(20)
    await c.disconnect()
    return len(ents), len(got)


async def main():
    end = time.time() + MINUTES * 60
    rows, levels, i = [], [50, 70, 85, 60, 30, 15], 0
    with open(OUT, "w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=["zeit", "pid", "pss_kb", "threads", "fds", "level", "temp_c", "ac", "entities", "states", "fehler"])
        w.writeheader()
        while time.time() < end:
            if EMU:
                adb("emu", "power", "capacity", str(levels[i % len(levels)]))
            err, n, s = "", 0, 0
            try:
                n, s = await asyncio.wait_for(one_session(), 90)
            except Exception as e:
                err = type(e).__name__
            row = dict(zeit=time.strftime("%H:%M:%S"), **sample(), **battery(), entities=n, states=s, fehler=err)
            w.writerow(row); f.flush(); rows.append(row)
            print(row, flush=True)
            i += 1
            await asyncio.sleep(40)
    ok = [r for r in rows if not r["fehler"]]
    pids = {r["pid"] for r in rows}
    first, last = rows[min(3, len(rows) - 1)], rows[-1]
    print(f"Runden {len(rows)}, fehlerfrei {len(ok)}, App-Prozesse {len(pids)}")
    print(f"Speicher {first['pss_kb']} → {last['pss_kb']} kB, Threads {first['threads']} → {last['threads']}, Handles {first['fds']} → {last['fds']}")
    print(f"Akkutemperatur max {max(r['temp_c'] for r in rows)} °C")
    leak = last["threads"] > first["threads"] + 10 or last["fds"] > first["fds"] + 30
    print("Alles OK" if len(ok) == len(rows) and len(pids) == 1 and not leak else "Auffällig")


if __name__ == "__main__":
    asyncio.run(main())
