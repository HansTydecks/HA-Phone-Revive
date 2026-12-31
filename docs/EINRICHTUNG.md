# Einrichtung

## 1. Gerät vorbereiten

- Auf Werkseinstellungen zurücksetzen, **kein Google-Konto** anlegen (sonst klappt der Device Owner
  nicht). WLAN verbinden.
- APK installieren: Datei aufs Gerät kopieren und öffnen, oder per USB
  `adb install phonerevive-x.y.z.apk`.
- Bei Android 4.4: Die App bringt alles selbst mit, Updates kommen über TLS 1.2.

## 2. Assistent

Beim ersten Start führt der Assistent in neun Schritten durch alles. Eine Leiste oben zeigt, wo
man ist; „Zurück“ geht immer.

1. **Start:** prüft das WLAN, sucht Home Assistant im Heimnetz (mDNS, `homeassistant.local`,
   Netz-Scan auf Port 8123) und testet, ob das Gerät ins Internet kommt (soll es nicht, siehe
   [SICHERHEIT.md](SICHERHEIT.md)).
2. **Gerät:** zeigt, was eingebaut ist, mit Tests zum Ausprobieren: Testton, Mikrofon-Pegel,
   Wake-Word sprechen („Okay Nabu“ usw., Erkennung auf dem Gerät), Kamera-Vorschau mit
   Gesichtserkennung, Live-Sensorwerte (Hand vors Display, Magnet für den Türkontakt),
   Bluetooth-Suche, NFC-Tag antippen. Dazu Akku, Root, Android-Version.
3. **Zweck:** Wandpanel, Panel mit Kamera, Sprach-Satellit, Küchen-Assistent, Türstation,
   Überwachung, Info-Display, Sensor-Box, Rechenknoten. Jede Karte sagt, ob das Gerät dafür
   taugt („Eingeschränkt: Kamera fehlt“). Dann den Raum antippen; der Name in HA wird
   vorgeschlagen („Küche Assistent“).
4. **Funktionen:** Vorauswahl je Zweck, in Gruppen; was die Hardware nicht kann, steht grau darunter.
5. **Verbinden:** Am einfachsten **„Automatisch einbinden“**: einmal mit einem HA-Administrator
   anmelden. Die App richtet die verschlüsselte ESPHome-Verbindung selbst ein, legt das Gerät im
   gewählten Bereich an, erlaubt ihm Aktionen und liest Steckdosen und Sensoren für die nächsten
   Schritte. Das Passwort wird nicht gespeichert, die Anmeldung danach widerrufen.
   Alternativ von Hand (Schlüssel eingeben) oder MQTT.
6. **Energie:** Steckdose für das Laden aus HA wählen (die passende ist meist vorausgewählt,
   z. B. „Steckdose Küche Tablet“), Ladebereich 20–80 %, „ohne Akku“. Mit Root schaltet die App
   das Laden selbst. Bei PV-Rechnen: Überschuss-Sensor aus HA, Projekt, Proxy im Heimnetz.
7. **Anzeige und PIN:** HA-Dashboard (Adresse vorausgefüllt) oder Lite-Panel bei alter WebView;
   Admin-PIN (mind. 4 Ziffern).
8. **Rechte:** fragt die nötigen Berechtigungen gleich ab; Akku-Optimierung aus, Kiosk-Sperre
   (Device Owner ab Android 5, darunter Vollbild als Startbildschirm).
9. **Fertig:** Zusammenfassung, Live-Status der HA-Verbindung und Ideen für den Anfang.

Admin-Zugang später: **5× schnell in die obere linke Ecke tippen**, dann PIN.

## 3. In Home Assistant

### ESPHome (empfohlen)

Mit „Automatisch einbinden“ im Assistenten sind die Schritte 1 und 2 schon erledigt.

1. **Einstellungen → Geräte & Dienste:** „Neu entdeckt: ESPHome“ → Hinzufügen → Schlüssel aus
   dem Assistenten eingeben. Wird nichts entdeckt (z. B. andere VLANs): Integration
   **ESPHome** hinzufügen, IP-Adresse des Geräts und Port 6053.
2. In den **Optionen** der Integration (Zahnrad beim Gerät)
   **„Erlauben, dass das Gerät Home-Assistant-Aktionen ausführt“** einschalten. Das braucht die App
   für: Steckdose schalten, PV-Wert lesen, Lite-Panel-Kacheln.
3. Sprach-Satellit: Beim Gerät erscheint ein Assist-Satellit. Pipeline wählen
   (**Einstellungen → Sprachassistenten**). Das Wake-Word erkennt das Gerät selbst
   (microWakeWord, auch auf Android 4.4); Auswahl unter „Wake-Word“. Alternativ den Schalter
   „Wake-Word in HA (Dauer-Streaming)“ (braucht openWakeWord). Ohne Wake-Word: Mikrofon-Taste
   im Kiosk oder Taste „Assist starten“. Mit einem lokalen Sprachmodell: siehe [LLM.md](LLM.md).
4. Bluetooth-Proxy: wird automatisch genutzt, sobald die Fähigkeit aktiv ist und die
   Standort-Berechtigung erteilt wurde.

### MQTT

1. Broker in HA (z. B. Mosquitto-Add-on) und MQTT-Integration einrichten.
2. Das Gerät erscheint über Discovery unter **MQTT → Geräte**.
3. Für Rückkanäle (Steckdose, PV-Wert, Lite-Panel):
   - Blueprint **„Aktionen über MQTT ausführen“** anlegen. Erlaubt-Liste und Präfixe so eng
     wie möglich halten.
   - `mqtt_statestream` in `configuration.yaml`, nur für die gebrauchten Entities:

     ```yaml
     mqtt_statestream:
       base_topic: homeassistant/statestream
       include:
         entities:
           - sensor.netzeinspeisung
           - light.flur
     ```
4. Sprach-Satellit und Bluetooth-Proxy gibt es nur über ESPHome.

## 4. Dashboard

- **WebView (ab Android ~7 mit aktueller WebView):** Entity „Dashboard-URL“ setzen, z. B.
  `http://homeassistant.local:8123/dashboard-flur/0?kiosk` (das `?kiosk` braucht
  [kiosk-mode](https://github.com/NemesisRE/kiosk-mode) aus HACS). Anmeldung einmal im Kiosk
  über den Admin-Zugang erledigen; HA merkt sich das Gerät.
- **Lite-Panel (Android 4.4 bis 6):** Entity „Lite-Panel Entities“ setzen, z. B.
  `light.flur=Flurlicht, switch.kaffee, sensor.aussen_temperatur=Draußen`.
  Tippen schaltet um. Zu alte WebViews (< Chromium 90) wechseln automatisch aufs Lite-Panel.
- **Bild:** Entity „Bild-URL“, z. B. eine von HA gerenderte Ansicht oder ein Bilderrahmen.
- Bildschirm an/aus und Helligkeit über die Licht-Entity „Bildschirm“, Timeout über
  „Bildschirm-Timeout“, Bewegung/Annäherung über den Blueprint oder die Schalter am Gerät.

## 5. Kiosk sperren (Device Owner)

Volle Kiosk-Sperre, stilles Update und Neustart aus HA gehen nur als Device Owner. Einmalig per USB
(Entwickleroptionen → USB-Debugging):

```bash
adb shell dpm set-device-owner de.phonerevive.app/.AdminReceiver
```

Klappt es nicht („already several accounts“), alle Konten unter Einstellungen → Konten entfernen.
Rückgängig: im Admin-Bereich der App „Device Owner aufgeben“; danach lässt sich die App normal
deinstallieren.

Ohne Device Owner: Im Assistenten den Geräteadministrator aktivieren (Bildschirm aus per Sperre)
und Phone Revive als Startbildschirm wählen.

## 6. Akkuschutz

| Weg | Voraussetzung | Wie |
|---|---|---|
| Root | Magisk o. ä. | App sucht beim Start den Ladeschalter im Kernel (`/sys/class/power_supply/…`). Taste „Root-Ladeschalter suchen“ in HA wiederholt die Suche. Funktioniert auch ohne HA. |
| Steckdose direkt | ESPHome + „Aktionen ausführen erlauben“ | Entity „Steckdose (Entity-ID)“ setzen, z. B. `switch.steckdose_flur`. |
| Steckdose per Blueprint | ESPHome oder MQTT | Blueprint „Akku 20–80 %“; geht auch für mehrere Geräte an einer Steckdose. |

- **Lademodus:** „Bereich“ (20–80 %), „Solar“ (bei PV-Überschuss bis zur Obergrenze, sonst nur bis
  zur Untergrenze), „Netzbetrieb“ (Gerät ohne Akku).
- **Sicherheit:** Ab 45 °C wird das Laden gestoppt, ab 42 °C kommt eine Warnung in „Akku-Warnung“.
  Ebenso, wenn der Akku über 90 % steigt, obwohl die Steckdose aus sein sollte.
- Aufgeblähte Akkus sind Brandgefahr. Gerät nicht in geschlossene Rahmen bauen, Akku ersetzen
  oder entfernen und „Netzbetrieb“ nutzen.

## 7. Rechnen mit Sonnenstrom (BOINC)

1. Konto beim Projekt anlegen (z. B. [Einstein@Home](https://einsteinathome.org/)) und dort den
   **Konto-Schlüssel** (account key) aus dem Profil kopieren.
2. In HA beim Gerät: „BOINC-Projekt“ wählen, „BOINC Konto-Schlüssel“ einfügen.
3. Überschuss angeben, eine der beiden Varianten:
   - **Am Gerät:** „Überschuss-Sensor (Entity-ID)“ setzen, z. B. `sensor.netzeinspeisung`
     (Watt, positiv = Überschuss; sonst „Sensor zeigt Netzbezug“ einschalten). Schwellen und
     Verzögerungen sind Entities (Standard: Start ab 300 W für 10 min, Stopp unter 100 W für 5 min).
   - **In HA:** Blueprint „PV-Rechnen“, schaltet „Rechnen erlaubt“ mehrerer Geräte nach Priorität.
4. „Rechenmodus“: „Bei PV-Überschuss“, „Immer“ oder „Aus“.

Das Gerät rechnet nur, wenn alles passt: unter 40 °C (einstellbar), Netzteil dran oder Akku über
50 %, niemand bedient das Gerät. Bei laufender Kamera und kurz vor der Temperaturgrenze nutzt es
höchstens 50 % der CPU. Den Grund für Pausen zeigt „Rechenstatus“.

Ein Gerät braucht beim Rechnen etwa 2–6 W. Das ist wenig Energie, aber ein echter Beitrag zur
Forschung.

## 8. Kamera

- Einzelbild: Kamera-Entity in HA (ESPHome), bei MQTT alle 10 s ein Bild.
- Stream: `http://<ip>:8080/stream.mjpeg`, Einzelbild `http://<ip>:8080/snapshot`
  (z. B. für go2rtc oder Frigate).
- Bewegung wird auf dem Gerät erkannt („Bewegung“, Empfindlichkeit einstellbar).

RTSP oder WebRTC (z. B. für Frigate oder flüssige Live-Ansicht im Dashboard) liefert go2rtc, das
den MJPEG-Stream umsetzt. Eintrag in der go2rtc-Konfiguration (Add-on oder Frigate):

```yaml
streams:
  flur_panel:
    - http://192.168.1.50:8080/stream.mjpeg
    - "ffmpeg:flur_panel#video=h264"
```

Mit gesetztem „Stream-Token“ (Entity am Gerät) ist der Stream nur noch mit `?token=…` erreichbar; die Entity „Stream-URL“ zeigt die vollständige Adresse.

## 9. Updates

Die Geräte haben keinen Internet-Zugang, deshalb liefert **Home Assistant** die Updates aus:

1. Neue APK (aus den GitHub-Releases, auf dem eigenen Rechner geladen) in den HA-Konfigurationsordner
   legen, z. B. `/config/phone_revive/phonerevive-1.2.0.apk`.
2. Aktion **„Phone Revive: Update im Heimnetz bereitstellen“** (`phone_revive.publish_update`) mit
   `apk: phone_revive/phonerevive-1.2.0.apk` ausführen. Sie kopiert die APK nach
   `/config/www/phone_revive/`, schreibt `update.json` und setzt die „Update-Quelle“ aller Geräte auf
   `http://<ha>:8123/local/phone_revive/update.json`. Mit `install: true` wird gleich installiert.
3. Die Geräte prüfen alle 6 Stunden („Update verfügbar“); „Update installieren“ bzw.
   `phone_revive.update_all` installiert. Als Device Owner still, sonst mit Android-Dialog.

Ohne die Integration geht es auch von Hand: `update.json` mit
`{"version": "1.2.0", "apk": "phonerevive-1.2.0.apk"}` neben die APK nach `/config/www/phone_revive/`
legen und die Entity „Update-Quelle“ setzen. Einzelne Geräte lassen sich auch über die Aktion
`esphome.<gerät>_update_installieren` mit `apk_url` aktualisieren. Ohne Update-Quelle prüft die App nichts.

## 10. Fehlersuche

| Problem | Lösung |
|---|---|
| HA findet das Gerät nicht | Gleiches Netz/VLAN? mDNS über Router erlaubt? Sonst IP manuell eintragen. |
| Gerät geht nach einer Weile offline | Akku-Optimierung aus; bei Xiaomi/Huawei/Samsung Autostart erlauben (siehe dontkillmyapp.com). |
| Steckdose schaltet nicht | „Aktionen ausführen erlauben“ in der ESPHome-Integration; Entity-ID prüfen; „Ladesteuerung“ zeigt den Grund. |
| Dashboard bleibt weiß | WebView zu alt → Anzeige „Lite-Panel“. |
| BOINC rechnet nicht | „Rechenstatus“ lesen; Konto-Schlüssel gesetzt? Projekt erreichbar? |
| App abgestürzt | Startet nach 3 s neu, Watchdog alle 5 min. Grund in „Letzter Absturz“. |

## Hinweis: Vollbild-Hinweis beim ersten Start

Android zeigt beim ersten Vollbild-Start einmalig „Zum Beenden des Vollbildmodus von oben wischen“.
Bis du auf OK tippst, nimmt der Bildschirm keine Berührungen an (auch nicht die Admin-Geste).
Per USB lässt sich der Hinweis vorab bestätigen:

```bash
adb shell settings put secure immersive_mode_confirmations confirmed
```

## Flotte

Die Integration **Phone Revive** (Ordner `custom_components/phone_revive`, über HACS als
benutzerdefiniertes Repository installierbar) findet alle Geräte automatisch, egal ob über ESPHome
oder MQTT eingebunden. Sie legt an:

- Sensoren *Geräte*, *Geräte online*, *Rechnende Geräte*, *Geräte mit Ladewunsch*,
  *Geräte mit Akku-Warnung*, *Geräte mit Update*. Die Attribute zeigen pro Gerät Akkustand,
  Temperatur, Version, Profil und Rechenstatus; *Rechnende Geräte* zeigt zusätzlich die Credits gesamt.
- Aktionen `phone_revive.update_all`, `phone_revive.restart_all` und
  `phone_revive.set_compute_allowed`.

Einrichten: Einstellungen → Geräte & Dienste → Integration hinzufügen → „Phone Revive“.
