# Sicherheit: Geräte nur im Heimnetz

Alte Android-Geräte bekommen keine Sicherheitsupdates mehr. Phone Revive ist deshalb so gebaut, dass
die Geräte **kein Internet brauchen**: Sie sprechen nur mit Home Assistant im Heimnetz.

## Was die App ohne Internet macht

| Funktion | Ohne Internet |
|---|---|
| Sprache (Assist), Wake-Word | Wake-Word läuft auf dem Gerät, Spracherkennung und Antwort in HA |
| Geräusch-Erkennung, Gesichter, Barcodes | auf dem Gerät (Modelle sind in der APK) |
| Uhrzeit | kommt von HA über die ESPHome-API, auf Wunsch stellt die App die Systemuhr (Device Owner oder Root) |
| Updates | liefert HA aus (`phone_revive.publish_update`, siehe EINRICHTUNG.md Abschnitt 9) |
| Dashboard, Kamerabilder in Popups | nur Adressen im Heimnetz verwenden |
| PV-Rechnen (BOINC) | braucht die Projekt-Server; nur über einen Proxy, siehe unten |

Die App baut von sich aus **keine Verbindung ins Internet** auf. Einzige Ausnahme ist die Prüfung der
Sperre (nächster Abschnitt), die sich mit dem Schalter „Internet-Sperre prüfen“ abschalten lässt.

## Sperre einrichten und prüfen

1. Im Router für die Geräte den Internet-Zugang sperren (z. B. FRITZ!Box: Kindersicherung → Zugangsprofil
   „Gesperrt“; OpenWrt/OPNsense: Firewall-Regel „LAN-Gerät → WAN verwerfen“; besser ein eigenes VLAN/WLAN
   für IoT-Geräte, das nur Home Assistant erreicht).
2. Die Geräte brauchen im Heimnetz: Home Assistant (8123), ESPHome-API (eingehend 6053), mDNS (5353 UDP).
   Für MQTT zusätzlich den Broker (1883).
3. Die App prüft alle 15 Minuten, ob sie 1.1.1.1, 8.8.8.8 oder 9.9.9.9 erreicht (nur TCP-Verbindungsaufbau,
   es werden keine Daten gesendet). Erreicht sie einen davon, geht **„Internet erreichbar (sollte aus sein)“**
   auf „Problem“. Die Flotten-Übersicht zählt solche Geräte in „Phone Revive Geräte mit Internet-Zugang“.
4. **SIM-Karten:** Ein Gerät mit SIM kann die Sperre über mobile Daten umgehen. „Mobile Daten aktiv“ warnt
   davor. Für das SMS-Gateway reicht eine SIM ohne Datentarif; mobile Daten im Gerät abschalten.

Automationsbeispiel:

```yaml
trigger:
  - platform: numeric_state
    entity_id: sensor.phone_revive_gerate_mit_internet_zugang
    above: 0
action:
  - service: notify.notify
    data:
      message: "Ein Phone-Revive-Gerät erreicht das Internet: {{ state_attr(trigger.entity_id, 'friendly_name') }}"
```

## Weitere Schutzmaßnahmen der App

- **ESPHome-Verschlüsselung** (Noise) ist im Wizard voreingestellt, der Schlüssel wird auf dem Gerät erzeugt.
- **Kamera-Stream** mit „Stream-Token“ absichern; Sprachnachrichten haben zufällige Adressen und verfallen nach einer Stunde.
- **SMS** werden nur an freigegebene Nummern gesendet; SMS von unbekannten Nummern werden gekennzeichnet.
- **Admin-Bereich** nur mit PIN (5× oben links tippen).
- Debug-Funktionen (Audio einspielen für Tests) gibt es nur in Debug-Builds.

## PV-Rechnen trotz Sperre

BOINC muss Arbeitspakete laden und Ergebnisse hochladen. Ohne Internet geht das nur über einen
**HTTP-Proxy im Heimnetz**, der ausschließlich die Projekt-Server erlaubt, z. B. Squid als HA-Add-on
oder auf dem Router:

```
# squid.conf (Auszug)
acl boinc dstdomain .einsteinathome.org .worldcommunitygrid.org .asteroidsathome.net .scienceunited.org .boinc.berkeley.edu
http_access allow boinc
http_access deny all
http_port 3128
```

Dann am Gerät die Entity „Rechnen: Proxy (host:port)“ auf z. B. `192.168.1.10:3128` setzen. Die Geräte selbst
bleiben gesperrt; der Proxy entscheidet, welche Server erreichbar sind. Das Anmelden beim Projekt
(Konto-Schlüssel) passiert wie bisher über HA.
