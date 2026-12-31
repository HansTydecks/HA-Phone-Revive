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
| Sprachassistent mit echter Assist-Pipeline (Mikrofon → Erkennung → Absicht schaltet Entity → Antwort) | – | ✓ | – |
| Durchsage aus HA (`assist_satellite.announce`), Gerät meldet „fertig“ | – | ✓ | – |
| Bluetooth-Proxy: Gerät als Scanner in HA angemeldet | – | – | ✓ (Funk im Emulator nicht verfügbar, Status „Bluetooth aus“) |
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
10. Absturz nach einer Durchsage: Das Ende der Wiedergabe meldete die App vom Hauptthread aus an
    HA, Android verbietet dort Netzwerkzugriffe. ESPHome und MQTT senden jetzt immer aus einem
    eigenen Thread. Nebeneffekt: HA bekommt „Durchsage fertig“ sofort statt nach seinem Timeout.
11. Ohne Bluetooth oder Standort scannte die App stumm ins Leere; jetzt zeigt „Bluetooth-Status“
    den Grund.

## Neuer Assistent auf Android 4.4 gegen echtes HA (Emulator API 19, HA 2026.2)

| Prüfung | Ergebnis |
|---|---|
| HA im Heimnetz gefunden (Netz-Scan, kein mDNS im Emulator) | ✓ `http://10.0.2.2:8123` |
| Internet-Prüfung warnt, wenn das Gerät ins Internet kommt | ✓ |
| Gerätetests: Testton, Wake-Word „Okay Nabu“ aus eingespielter Aufnahme erkannt, Kamera-Vorschau, Live-Sensorwerte | ✓ |
| Zweck-Karten zeigen Einschränkungen (Sensor-Box: „Bluetooth-Proxy fehlt“) | ✓ |
| Automatisch einbinden: Login, ESPHome-Eintrag mit Schlüssel, Bereich, Aktionen erlaubt | ✓ (43 Entities, Eintrag „loaded“) |
| Steckdose aus HA vorausgewählt („Steckdose Küche Tablet“), eigene Schalter ausgeblendet | ✓ |
| PV-Sensor aus HA vorgeschlagen („Netzeinspeisung 850 W“) | ✓ |
| Fertig: Live-Status „Verbunden“ nach Neustart des Dienstes | ✓ |
| Zweiter Durchlauf von vorn (App-Daten gelöscht) | ✓ |

Dabei gefunden und behoben:

12. Nach einem Neustart des Dienstes blieb HA am alten ESPHome-Server hängen: `stop()` trennte erst
    die Verbindungen und schloss dann den Socket, HA verband sich dazwischen neu. Jetzt wird erst
    der Socket geschlossen; Verbindungen, die während des Stoppens ankommen, werden abgewiesen.
13. Absturz im Gerät-Schritt auf Android 4.4: `"85 %, …".format()` las „%,“ als Formatangabe.
14. Umlaute im Gerätenamen wurden zu Bindestrichen („k-che“), jetzt „kueche“.
15. Wurde der Assistent erneut geöffnet, setzte er die gewählten Funktionen auf die Standardwerte zurück.
16. Unter Android 4.4 wurde der adb-Befehl für den Device Owner angezeigt, den es dort nicht gibt.
17. Ohne Farb-Emoji (Android vor 6) erschienen leere Kästchen; jetzt ohne Symbole bzw. „!“.

## Werkzeuge für ein Sprachmodell (`test_ha_tools.py`, echtes HA, auch in der CI)

23 Prüfungen: Dienste mit Raumnamen („in der Küche“), Fehlermeldung mit Raumliste bei unbekanntem
Raum, alle sechs Skript-Blueprints, Skripte als LLM-Werkzeuge (Name, Beschreibung, Felder über die
Assist-API), Geräusch-Hinweis mit eigener Aktion, Klingel mit Kamerabild und „Öffnen“, Barcode auf
die Einkaufsliste, Sprachnachricht im Zielraum. Gefunden und behoben: HA liest `"+49…"` und
Barcodes in Vorlagen als Zahl (das + und führende Nullen gingen verloren); eine Bedingung mit
Bereichs-ID statt Wahrheitswert war nie erfüllt.

## Ohne Android-Gerät mit dem Demo-Satelliten (auch in der CI)

Der Demo-Satellit nutzt denselben Core wie die App:

- `test_voice.py`: echte Assist-Pipeline in HA (Test-Spracherkennung, HA-Absichten, Demo-
  Sprachausgabe). Audio kommt an, „Schalte Testlicht ein“ schaltet die Entity, Antwort
  „Testlicht eingeschaltet“ und die Audio-URL kommen zurück, Ereignisfolge
  Start → STT → Absicht → TTS → Ende; Durchsagen kommen an.
- `test_ble.py`: HA meldet den Satelliten als Bluetooth-Scanner an und sieht einen simulierten
  Sensor mit Name, Adresse und Herstellerdaten.

## Hinweise aus dem Test

- Android zeigt beim ersten Vollbild einmalig einen Hinweis, der alle Berührungen abfängt,
  bis man OK tippt (siehe EINRICHTUNG.md).
- Als Device Owner lässt sich die App nicht per `am force-stop` beenden (gewollt).

## Root-Laden im Emulator (`test_root_charge.py`, Android 7)

Emulatoren haben weder App-Root noch einen Ladeschalter. Der Test baut beides nach: ein Test-`su`,
das wie Magisk an einen Root-Daemon weiterreicht (Apps dürfen wegen `no_new_privs` keine
setuid-Programme nutzen), und den Schalter `/sys/kernel/debug/google_charger/chg_suspend` auf
einem tmpfs. Das Skript spielt den Kernel und zieht bei „1“ das Netzteil des Emulators.

| Prüfung | Ergebnis |
|---|---|
| App erkennt Root (Button „Root-Ladeschalter suchen“) | ✓ |
| Suche schaltet den Schalter, sieht „lädt nicht mehr“, gibt ihn wieder frei | ✓ |
| Lademethode „Root: …/chg_suspend“ | ✓ |
| 85 %: App schreibt „1“ (Laden aus), Ladewunsch aus | ✓ |
| 15 %: App schreibt „0“ (Laden an), Ladewunsch an | ✓ |

## Dauerlauf im Emulator (`soak_android.py`, Android 7, 60 Minuten)

58 Runden: jede Minute neu verbinden, alle Entities und Zustände holen, Akku 15–85 % verstellen.

| Wert | Anfang | Ende |
|---|---|---|
| Fehlerfreie Runden | | 58 von 58 |
| App-Prozess | 1 | derselbe (kein Absturz, kein Neustart) |
| Speicher (PSS) | 24,9 MB | 25,6 MB |
| Threads | 30 | 33 (seit Minute 20 konstant) |
| Datei-Handles | 80 | 80 |

Kein Speicher-, Thread- oder Socket-Leck, auch nicht durch die neuen Sende-Threads pro
Verbindung. Die Akkutemperatur meldet der Emulator nicht (0 °C); dafür braucht es ein echtes
Gerät.

## Nicht im Emulator prüfbar

- **Root-Ladeschalter auf echten Modellen:** welcher der 30 bekannten Schalter auf einem Gerät
  wirkt, hängt vom Kernel ab. Der Weg App → `su` → Schalter → Akku-Regel ist oben geprüft.
- **IR-Sender:** keine IR-Hardware im Emulator.
- **BLE-Funk:** Der Bluetooth-Stack des Emulators startet ohne Hardware-Beschleunigung nicht. Der
  Weg zu HA ist mit dem Demo-Satelliten geprüft, der Android-Scanner nur gebaut.
- **Wärme und Akku im 48-Stunden-Dauerlauf:** braucht echte Akkus.
- **BOINC mit angemeldetem Projekt:** braucht Internet und ein Konto beim Projekt. Gestartet,
  gesteuert und über GUI-RPC abgefragt wurde der Client.

Für diese Punkte: `test_android_device.py`, `test_voice.py --device`, `test_ble.py --device` und
`soak_android.py` (Dauerlauf mit CSV von Akku, Temperatur, Speicher) laufen auch gegen ein
echtes Gerät.
