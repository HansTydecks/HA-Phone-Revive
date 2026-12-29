#!/system/bin/sh
# Test-su NUR für den Emulator: gibt JEDER App Root, indem es Befehle an einen Root-Daemon auf
# 127.0.0.1:4711 weiterreicht (so arbeiten auch Magisk und Co.: Apps dürfen wegen no_new_privs
# keine setuid-Programme nutzen). Der Daemon wird von test_root_charge.py per `adb root` gestartet.
[ "$1" = "-c" ] || { echo "nur su -c BEFEHL" >&2; exit 1; }
out=$( { echo 'exec 2>&1'; echo "$2"; echo 'echo "__RC=$?"'; echo exit; } | toybox nc 127.0.0.1 4711 )
rc=$(echo "$out" | sed -n 's/^__RC=//p' | tail -n 1)
echo "$out" | grep -v '^__RC='
exit ${rc:-1}
