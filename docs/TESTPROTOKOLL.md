# Testprotokoll

Stand: 29.12.2026, Release-APK (R8-minimiert, mit BOINC) auf Android-Emulatoren ohne
Hardware-Beschleunigung, gegen einen echten Home-Assistant-Kern (2026.2) mit der
ESPHome-Integration. Skript: `tests/integration/test_android_device.py`.

## Matrix

| Prüfung | Android 4.4 (API 19) | Android 7 (API 24) | Android 14 (API 34) |
|---|---|---|---|
| Installation, Start, Assistent durchlaufen | ✓ | ✓ | ✓ |
| Geräteerkennung (Kamera, Sensoren, WebView-Version, Device Owner) | ✓ | ✓ | ✓ |
| Profil | Wandpanel mit Kamera | Überwachungskamera | Wandpanel, dann mit Kamera |
| Device Owner, Kiosk-Sperre (Lock Task) | – (ab Android 5) | ✓ | ✓ |
| Berechtigungen als Device Owner selbst erteilt | – (keine Laufzeit-Rechte) | ✓ | ✓ |
| ESPHome mit Verschlüsselung, Einrichtung in HA | ✓ (61 Entities) | ✓ (48) | ✓ (59) |
| MQTT-Discovery und Befehle | ✓ (60 Einträge) | – | – |
| Bildschirm an/aus, Helligkeit aus HA | ✓ | ✓ | ✓ |
| Kamerabild über ESPHome, MJPEG-Server | ✓ | ✓ | ✓ |
| Stream-Token (ohne → 403, mit → Bild) | – | – | ✓ |
| Bewegungsmelder, Geräuschpegel | – | ✓ | Bewegung ✓ |
| Lichtsensor | ✓ | – | ✓ |
| Akku 15 % → Ladewunsch → Gerät schaltet Steckdose in HA an | ✓ | ✓ | ✓ |
| Akku 85 % → Steckdose aus | ✓ | ✓ | ✓ |
| Flotten-Integration erkennt das Gerät | ✓ | ✓ | ✓ |
| Profilwechsel aus HA (Dienst startet neu) | ✓ | – | ✓ |
| BOINC-Client startet, Rechenmodus aus HA | ✓ | – | – |
| Admin-Geste und PIN (falsche PIN abgewiesen) | ✓ | – | – |
| Neustart aus HA, App startet nach dem Booten selbst | – | ✓ | – |
| Lite-Panel / WebView | Lite-Panel ✓ | Lite-Panel ✓ | WebView, Renderer-Absturz abgefangen |

„–“ heißt: auf dieser Version nicht geprüft oder nicht möglich.

## Dabei gefundene und behobene Fehler

1. Absturz beim Start: Das Lite-Panel griff auf den Dienst zu, bevor er fertig war.
2. Die Admin-Geste (5× oben links) kam nie an, weil WebView und Lite-Panel die Berührungen
   verbrauchten.
3. HA warf einen Fehler beim Lautsprecher-Status „Durchsage“; jetzt wird „spielt“ gemeldet.
4. PV-Rechnen war unter Android 5 gesperrt, obwohl BOINC ab 4.4 läuft.
5. Beim Neustart des Dienstes blieben Empfänger und die TTS-Verbindung hängen.
6. Diagnosewerte (IP, Laufzeit, Speicher) erschienen erst nach 30 Sekunden.
7. Ein Absturz des WebView-Renderers riss die ganze App mit (Android 8+). Jetzt wird die Ansicht
   neu aufgebaut; nach drei Abstürzen in 10 Minuten zeigt der Kiosk das Lite-Panel.
8. Der Assistent zeigte „Kein Netzwerk“, wenn das WLAN nach dem Booten erst später kam.
9. Das Stream-Token für die Kamera ließ sich nirgends setzen; jetzt Entity „Stream-Token“.

## Hinweise aus dem Test

- Android zeigt beim ersten Vollbild einmalig einen Hinweis, der alle Berührungen abfängt,
  bis man OK tippt (siehe EINRICHTUNG.md).
- Als Device Owner lässt sich die App nicht per `am force-stop` beenden (gewollt).

## Nicht im Emulator prüfbar

Root-Ladeschalter, IR-Sender, Bluetooth-Proxy mit echten BLE-Geräten, Wärmeverhalten und
Akkualterung im Dauerlauf, Sprachassistent mit echter Assist-Pipeline, BOINC mit angemeldetem
Projekt (braucht Internet und ein Konto). Diese Punkte brauchen echte Geräte.
