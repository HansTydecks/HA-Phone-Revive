# Plan: HA Phone Revive – alte Android-Geräte als Home-Assistant-Satelliten

## Stand der Umsetzung (Dezember 2026)

Umgesetzt und getestet:

- **Core (JVM):** ESPHome-API-Server (Klartext und Noise), MQTT-Discovery, Akku-Regelung mit
  Hysterese und Temperaturschutz, Root-Ladeschalter-Suche, PV-Überschuss-Erkennung, Rechen-Wächter,
  BOINC-GUI-RPC. Unit-Tests, dazu Tests gegen aioesphomeapi, einen MQTT-Broker, einen echten
  BOINC-Client und den Home-Assistant-Kern (ESPHome-Integration mit Verschlüsselung, Befehle,
  Kamera, Geräte-Aktionen, Rückkanal Gerät → HA).
- **App:** Dienst mit Watchdog und Neustart nach Absturz, alle Fähigkeiten aus Abschnitt 6
  (Kamera mit MJPEG statt RTSP), Kiosk mit WebView, Lite-Panel und Bildmodus, Assistent,
  Admin-Bereich, Updates (inzwischen über HA im Heimnetz). Baut mit minSdk 19, Lint ohne Fehler.
- **HA:** vier Blueprints, im echten HA-Kern getestet; Integration `phone_revive` (HACS) für die
  Flotten-Übersicht mit Sammel-Aktionen.
- **Geräte-Tests** mit der Release-APK auf Emulatoren mit Android 4.4, 7 und 14 gegen einen echten
  HA-Kern, siehe [TESTPROTOKOLL.md](TESTPROTOKOLL.md). Dabei gefundene Fehler sind behoben.
- **CI und Release** über GitHub Actions.
- **Ausbau (zweite Runde):** Wake-Word auf dem Gerät (microWakeWord, auch Android 4.4),
  Timer und Weiterreden im Sprachassistenten, Geräusch-Erkennung (Rauchmelder/CO ohne KI, YAMNet
  für Glasbruch, Baby, Hund …), Gesichtserkennung und Barcode-Scanner, Türkontakt über den
  Magnetsensor, Tasten und Gesten, Hinweise mit Kamerabild und Antwortknöpfen, NFC-Tags,
  SMS-Gateway, Sprachnachrichten von Raum zu Raum.
- **Nur Heimnetz:** keine Internet-Zugriffe der App; Updates und BOINC über HA bzw. einen Proxy
  im LAN; das Gerät meldet, ob es ins Internet käme ([SICHERHEIT.md](SICHERHEIT.md)).
- **Neuer Assistent:** erkennt und testet die Hardware, fragt nach dem Zweck und Raum, bindet
  das Gerät selbst in HA ein und schlägt Steckdose und PV-Sensor vor.
- **Werkzeuge für ein lokales Sprachmodell:** Dienste und Skript-Blueprints, die Assist als
  Werkzeuge nutzen kann ([LLM.md](LLM.md)).

Abweichungen vom Plan:

- `targetSdk 28` statt aktuell: Android 14+ installiert ab targetSdk 23. So bleiben der
  BOINC-Client ausführbar und Kamera/Mikrofon im Hintergrunddienst ohne Zusatzregeln nutzbar.
  Nachteil: Play Protect warnt bei der Installation.
- Kamera über die Camera1-API auf allen Versionen (läuft von 4.4 bis heute), Stream als MJPEG.
- Wake-Word: zuerst über HA (openWakeWord), inzwischen auch auf dem Gerät (microWakeWord).
- BOINC läuft schon ab Android 4.4 (die offiziellen Binärdateien brauchen API 16).
- Ava Pro wurde nicht als Code-Quelle genutzt; das Protokoll folgt `api.proto` von aioesphomeapi.

Bewusst nicht umgesetzt (Entscheidung für v1):

- **RTSP/H.264-Stream:** MJPEG läuft auf jedem Gerät ab 4.4 ohne Hardware-Encoder-Eigenheiten.
  Wer RTSP oder WebRTC braucht, lässt go2rtc den MJPEG-Stream umsetzen (siehe EINRICHTUNG.md).
  Ein eigener H.264-Encoder würde je Gerät andere MediaCodec-Fehler bringen und Wärme erzeugen.
- **Übersetzungen:** Die App ist deutschsprachig. Englische Texte gibt es in der HA-Integration.

Sprachassistent (echte Assist-Pipeline, auf Android 7), Bluetooth-Proxy (gegen die
HA-Bluetooth-Integration), Root-Laden (App → su → Schalter → Akku-Regel, im Emulator mit
nachgebautem Schalter) und ein Dauerlauf im Emulator sind inzwischen getestet. Nur mit echter
Hardware prüfbar und daher offen: welcher Root-Schalter auf konkreten Modellen wirkt, IR-Sender,
BLE-Funk, Wärmeverhalten im 48-Stunden-Dauerlauf, BOINC mit angemeldetem Projekt (siehe
TESTPROTOKOLL.md).

## Context

Alte Smartphones und Tablets haben noch Display, Kamera, Mikrofon, Lautsprecher, Sensoren, Bluetooth und eine CPU. Die vorhandenen Kiosk-Apps (Fully Kiosk, WallPanel, Companion App, Ava/Ava Pro) decken jeweils nur einen Teil ab, und keine kümmert sich um Akkuschutz oder PV-Überschuss.

Ziel ist **eine APK zum Sideloaden**, die
1. per **Setup-Wizard** auf einen Einsatzzweck eingerichtet wird (Wandpanel, Panel mit Kamera, Überwachungskamera, Info-Display, Sprach-Satellit, Sensor-/BLE-Box, Rechenknoten),
2. danach als **Satellit** im lokalen Netz an Home Assistant hängt und komplett über HA gesteuert wird,
3. den **Akku zwischen 20 und 80 %** hält (per smarter Steckdose oder bei Root direkt),
4. bei **PV-Überschuss** Rechenleistung für ein gemeinnütziges Projekt (BOINC) bereitstellt.

Das Repository ist leer (Branch `claude/funny-ride-l5fzsz`, noch kein Commit). Alles wird neu angelegt.

**Deine Vorgaben aus den Rückfragen:** beide Protokolle (ESPHome-API und MQTT), Unterstützung ab Android 4.4, Laden per smarter Steckdose und auf gerooteten Geräten direkt.

**Vorher prüfen:** [knoop7/Ava-Pro](https://github.com/knoop7/Ava-Pro) setzt schon ESPHome-Protokoll, Kiosk, Sprach-Satellit und BLE-Proxy auf Android 5–16 um. In Phase 0 lesen wir seinen Code und die Lizenz als Referenz für das ESPHome-Protokoll. Wir übernehmen Code nur, wenn die Lizenz es erlaubt.

---

## 1. Architektur

```
┌──────────────────────── Android-App "Phone Revive" ───────────────────────┐
│  Setup-Wizard ──► Profil (Konfiguration) ──► Capability-Registry          │
│                                                                           │
│  Capabilities (einzeln an/aus, je nach Profil und Gerät):                 │
│   Display/Kiosk · Kamera/Stream · Bewegung · Audio/TTS · Mikrofon/Assist  │
│   Sensoren · BLE-Proxy · IR-Sender · Akku-Manager · Compute (BOINC)       │
│   Geräteverwaltung (Watchdog, Updates, Neustart)                          │
│                  │  internes Entity-Modell (Sensor, Switch, Number, …)    │
│        ┌─────────┴──────────┐                                             │
│   ESPHome-API-Server   MQTT-Client (HA-Discovery)  ◄── Transport-Adapter  │
└────────┼────────────────────┼─────────────────────────────────────────────┘
         ▼ Port 6053, mDNS     ▼ Mosquitto
   ┌────────────────── Home Assistant ──────────────────┐
   │ ESPHome- bzw. MQTT-Integration (Bordmittel)        │
   │ Blueprints: Akku 20–80 %, PV-Rechnen, Bewegung→Licht│
   │ später optional: HACS-Integration "phone_revive"   │
   │  (Flotten-Übersicht, Konfiguration, APK-Updates)    │
   └────────────────────────────────────────────────────┘
```

**Kernidee:** Jede Fähigkeit meldet ihre Werte über ein **internes Entity-Modell**. Zwei Adapter übersetzen dieses Modell:
- **ESPHome-Native-API** (Standard): Protobuf über TCP 6053, Noise-Verschlüsselung, mDNS `_esphomelib._tcp`. HA findet das Gerät von selbst. Sprach-Satellit, BLE-Proxy, Kamera und Media-Player sind Teil des Protokolls.
- **MQTT mit HA-Discovery** (Alternative): für Leute mit Broker. Bietet Sensoren, Schalter, Kamera als Bild-Topic und Benachrichtigungen. Sprach-Satellit und BLE-Proxy gibt es nur per ESPHome.

So schreiben wir jede Fähigkeit nur einmal, egal welches Protokoll läuft.

## 2. Android-Version und Build-Strategie (ab 4.4 / API 19)

- **Eine Codebasis und als Ziel eine APK:** `minSdk 19`, `targetSdk` aktuell. Android 14+ verweigert die Installation von Apps mit zu altem targetSdk, deshalb muss es aktuell sein.
- **Wenige Abhängigkeiten:** Neue AndroidX-Versionen verlangen standardmäßig minSdk 23. Deshalb nutzen wir vor allem Framework-APIs und klassische Views, kein Compose. Bibliotheken nehmen wir nur, wenn sie API 19 können (OkHttp 3.12.x für Legacy oder eigener Socket-Code, Paho MQTT, Noise-Java, Protobuf-lite).
- **Fähigkeiten zur Laufzeit erkennen statt Versionsweichen im Profil:**

| Bereich | 4.4 (API 19–20) | 5–6 (21–23) | 7+ (24+) |
|---|---|---|---|
| Kamera | Camera1-API | Camera2 | Camera2 |
| Video-Encoder | MediaCodec (begrenzt) | MediaCodec H.264 | MediaCodec H.264 |
| Dashboard | **Lite-Panel** (nativ) oder Server-Screenshot | WebView eingeschränkt | WebView (HA-Frontend voll) |
| Kiosk | Home-Launcher + Immersive Mode | Lock-Task / Device Owner | Device Owner + Lock-Task |
| BLE-Scan | alte LeScan-API | Scanner-API | Scanner-API |
| BOINC | vermutlich nicht | ja | ja |

- **Dashboards auf alten Geräten:** Die WebView von 4.4 kann das HA-Frontend nicht anzeigen. Dafür gibt es zwei Wege:
  - **Lite-Panel:** native Kacheln (Uhr, Wetter, Schalter, Sensorwerte). Die Geräte holen die Zustände über die ESPHome-State-Subscription bzw. MQTT.
  - **Screenshot-Modus:** HA rendert das Dashboard serverseitig als Bild, z. B. mit einem Puppeteer-Add-on, und das Gerät zeigt es an.
- **Risiko:** Ob aktuelles Gradle/AGP und Kotlin noch minSdk 19 bauen, prüft Spike 0.1. Geht das nicht, bauen wir aus derselben Codebasis zwei Varianten: `legacy` (API 19–20) und `modern` (21+).

## 3. Setup-Wizard

1. Sprache und WLAN-Check
2. **HA finden** per mDNS bzw. HA-URL; Protokoll wählen: ESPHome (Standard) oder MQTT (Broker-Daten)
3. **Profil wählen.** Das Profil setzt nur die Startwerte der Capabilities, alles bleibt später änderbar:
   - Wandpanel (Dashboard, Bildschirm an bei Bewegung oder Annäherung)
   - Wandpanel mit Kamera (zusätzlich Stream und Bewegungsmelder)
   - Überwachungskamera (Bildschirm aus, Stream, Bewegung, Geräuschpegel)
   - Info-Display (eine feste Ansicht: Uhr, Kalender, Abfahrten, Bilderrahmen)
   - Sprach-Satellit/Lautsprecher (Assist, TTS, Durchsagen)
   - Sensor-/BLE-Box (Bildschirm aus, BLE-Proxy, Sensoren)
   - Rechenknoten (nur Compute und Akku-Manager)
4. **Gerätetest:** welche Sensoren, Kameras, IR, Root und Device Owner es gibt; das Ergebnis wird angezeigt
5. **Berechtigungen** passend zum Profil anfordern: Kamera, Mikrofon, Akku-Optimierung aus, Overlay
6. **Kiosk härten:** Anleitung für `adb shell dpm set-device-owner …`, mit Prüfung. Ohne ADB: als Home-App setzen
7. **Akku-Strategie:** Root gefunden → direkte Steuerung. Sonst → Steckdose (die Zuordnung zur Steckdose passiert in HA per Blueprint)
8. **Kopplung:** Encryption-Key bzw. MQTT-Zugangsdaten. Das Gerät erscheint in HA. Danach ist der Wizard fertig, ein PIN-geschützter Admin-Zugang bleibt.

## 4. Akku-Manager (20–80 %)

- **Logik in der App:** Hysterese mit einstellbarer Unter- und Obergrenze (Standard 20/80, als `number`-Entities in HA). Die App veröffentlicht die Entity **`Ladewunsch`** (binary_sensor), dazu Akkustand, Ladezustand, Temperatur, Spannung und Gesundheit.
- **Ausführung über zwei Wege:**
  - **Root:** Die App schreibt direkt in Kernel-Schalter, z. B. `/sys/class/power_supply/battery/charging_enabled`, `input_suspend`, `battery_charging_enabled`, `charge_control_limit`. Welche es gibt, hängt vom Gerät ab. Wir ermitteln sie automatisch aus einer Kandidatenliste, wie das Magisk-Modul ACC es macht. Funktioniert auch ohne HA-Verbindung.
  - **Smarte Steckdose:** Ein Blueprint in `ha/blueprints/` schaltet die Steckdose nach `Ladewunsch`. Das funktioniert für beide Protokolle gleich. Mit ESPHome kann die App die Aktion auch direkt aufrufen.
- **Sicherheitsregeln (immer aktiv):** Bei Akkutemperatur über 45 °C wird das Laden gestoppt, Compute und Kamera werden gedrosselt und HA bekommt eine Warnung. Bei über 90 % mit Netzteil dran („Steckdose reagiert nicht“) gibt es eine Warnung. Hinweis im Wizard zu aufgeblähten Akkus: Dauerbetrieb am Netz plus Hitze ist Brandgefahr. Option „Akku entfernt / Netzbetrieb“ für Geräte mit Akku-Attrappe.
- **Mehrere Geräte an einer Steckdose:** Der Blueprint unterstützt Gruppen (Logik: „laden, solange ein Gerät unter der Untergrenze ist“). Ein schaltbarer USB-Hub kann später ergänzt werden.

## 5. PV-Überschuss → Rechnen

- **Engine:** Wir binden den **BOINC-Client** (LGPL) als Binärdatei pro ABI ein. Die App steuert ihn lokal über GUI-RPC (Port 31416, nur localhost): Projekt anmelden, rechnen, pausieren. Projekte, die nach aktuellem Stand ARM/Android unterstützen: **Einstein@Home**, **World Community Grid**, **Asteroids@Home**. Die Auswahl erfolgt im Wizard, Wechsel später über HA.
- **Regel, fest eingebaut:**
  - HA-Seite (Blueprint „PV-Rechnen“): Eingabe ist ein Überschuss-Sensor (Einspeiseleistung oder PV minus Verbrauch). Start bei Überschuss über X W für 10 Minuten, Stopp unter Y W für 5 Minuten. Dann wird `Rechnen erlaubt` auf den Geräten gesetzt, nach Priorität gestaffelt. Ein grober Leistungsbedarf pro Gerät (ca. 2–6 W) wird mitgemeldet, damit HA nur so viele Geräte zuschaltet, wie der Überschuss trägt.
  - Geräte-Seite (lokale Wächter, haben immer Vorrang): Akkutemperatur unter ca. 40 °C, Gerät lädt oder Akku über 50 %, Bildschirm-Interaktion pausiert, Kamera-Profile rechnen nur mit wenigen Kernen.
  - **Synergie Solarladen:** Bei Überschuss darf bis zur Obergrenze geladen werden, ohne Sonne nur bis zur Untergrenze.
- **Entities:** `Rechnen erlaubt` (switch), `Rechnet` (binary_sensor), CPU-Last, erledigte Arbeitspakete und Credits als Sensoren.
- Ehrlich gesagt: Pro Gerät ist das wenig Energie. Der Hauptnutzen ist der gemeinnützige Beitrag. Wärme und Akkualterung bremsen die Wächter.

## 6. Weitere Fähigkeiten (Satelliten-Funktionen)

- **Display:** Bildschirm an/aus (Device Owner `lockNow` bzw. Wakelock), Helligkeit als `light`/`number`, URL/Ansicht als `select`/`text`. Bildschirm geht an bei Bewegung (Kamera-Frame-Diff), Annäherung (Näherungssensor) oder auf HA-Befehl.
- **Kamera:** RTSP-Server (H.264 über MediaCodec) bzw. MJPEG als Fallback auf alten Geräten. Einbindung über go2rtc in HA oder Frigate. Bewegungserkennung auf dem Gerät als `binary_sensor`. Wenig fps und niedrige Auflösung als Standard wegen Wärme.
- **Audio:** Media-Player (TTS, Durchsagen, Türklingel), Geräuschpegel als Sensor. **Assist-Satellit** mit Wake-Word auf dem Gerät (microWakeWord/TFLite), nur über ESPHome.
- **Sensoren:** Licht, Näherung, Beschleunigung (z. B. „Waschmaschine fertig“ über Vibration), Luftdruck, Akkutemperatur, WLAN-RSSI.
- **BLE-Proxy:** Weiterleitung der BLE-Werbepakete per ESPHome (für Raumerkennung und BLE-Sensoren).
- **IR-Sender** (ConsumerIrManager, bei manchen alten Samsung-/Xiaomi-Geräten): als HA-Aktion bzw. `button`.
- **Taschenlampe/Vibration:** als `light`/`siren`.

## 7. Robustheit („Gerät interessiert mich nicht mehr“)

- Foreground-Service mit passendem `foregroundServiceType` (Kamera, Mikrofon, Daten). Start beim Booten. Bitte um Ausnahme von der Akku-Optimierung. Hinweise zu Herstellern, die Apps abschießen (dontkillmyapp).
- Watchdog: Der Service startet sich selbst neu und meldet in HA „zuletzt gesehen“ und Fehler. Neustart per HA-Button (Device Owner ab API 24, sonst Root).
- **Updates aus der Ferne:** Die App prüft GitHub Releases oder eine von HA ausgelieferte APK. Mit Device Owner wird still installiert, sonst gibt es einen Hinweis.
- Die gesamte Konfiguration ist als Entities in HA erreichbar. Lokal gibt es nur den PIN-Admin.

## 8. Repo-Struktur (neu anzulegen)

```
android/                      Gradle-Projekt
  app/src/main/java/.../
    core/        Service, Config, CapabilityRegistry, EntityModel
    transport/   esphome/ (Protobuf, Noise, mDNS), mqtt/ (Discovery)
    capability/  display/, camera/, audio/, assist/, sensors/, ble/,
                 battery/ (RootChargeControl, ChargePolicy), compute/ (BoincRpc), ir/
    wizard/      Schritte und Profile
    kiosk/       DeviceOwnerReceiver, LockTask, Launcher-Modus
  app/src/main/proto/        ESPHome api.proto (aus esphome/aioesphomeapi)
ha/blueprints/               akku_20_80.yaml, pv_rechnen.yaml, bewegung_bildschirm.yaml
ha/custom_components/phone_revive/   (Phase 4, optional über HACS)
docs/                        Geräteliste, Einrichtung, Root-Ladeschalter-Datenbank
.github/workflows/           Build, Tests, Release-APK
```

## 9. Roadmap

| Phase | Inhalt | Ergebnis |
|---|---|---|
| **0 – Spikes** | 0.1 Toolchain für minSdk 19. 0.2 ESPHome-API-Server mit einem Sensor, den HA findet. 0.3 MQTT-Discovery mit einem Sensor. 0.4 Root-Ladeschalter auf deinem gerooteten Gerät. 0.5 WebView-Test mit HA-Frontend auf deinen alten Geräten. 0.6 Ava-Pro-Code und -Lizenz auswerten. | Machbarkeit belegt, Geräteliste |
| **1 – MVP** | Service, Boot-Start, Entity-Modell, beide Adapter, Akku-Sensoren und Akku-Manager (Root und Steckdose) plus Blueprint, einfacher Kiosk mit WebView und Bildschirmsteuerung, Wizard-Grundgerüst | Wandpanel mit Akkuschutz |
| **2 – Kiosk & Kamera** | Device-Owner-Kiosk, Lite-Panel für 4.4, Kamera-Stream (RTSP/MJPEG), Bewegung, Sensoren, Media-Player/TTS | Panel mit Kamera, Überwachungskamera |
| **3 – Sprache & BLE** | Assist-Satellit, BLE-Proxy, IR | Sprach-Satellit, BLE-Box |
| **4 – PV-Rechnen & Flotte** | BOINC-Einbindung, PV-Blueprint, Wächter; Updates aus der Ferne; optional HACS-Integration für die Flotten-Übersicht | Rechenknoten, wartungsarmer Betrieb |
| **5 – Feinschliff** | Doku, Gerätedatenbank, Übersetzungen, Release-Pipeline | v1.0 |

## 10. Verifikation

- **Unit-Tests (JVM):** Lade-Hysterese, PV-Wächter, Entity-Mapping auf ESPHome-Protobuf und MQTT-Discovery-Payloads, Erkennung der Root-Sysfs-Pfade (mit nachgebautem Dateisystem).
- **Protokoll-Tests:** Python-Test mit `aioesphomeapi` (offizieller HA-Client) gegen die App im Emulator: verbinden, Entities auflisten, Zustände, Befehle. Bei MQTT: Mosquitto im Container, Discovery-Topics prüfen.
- **Emulator-Matrix in CI:** API 19, 21, 24, 29, 34+ (Installation, Boot-Start, Service läuft, Wizard per Espresso/UI Automator).
- **End-to-End:** HA im Docker (`ghcr.io/home-assistant/home-assistant`) mit ESPHome- und MQTT-Integration. Das Gerät wird automatisch gefunden, die Blueprints schalten eine Template-Steckdose bei 20/80 %, ein simulierter Überschuss-Sensor schaltet „Rechnen“.
- **Echte Geräte:** deine alten Handys (Root und ohne Root, ältestes 4.4) mit 48-Stunden-Dauerlauf: Akku bleibt in 20–80 %, Temperatur wird protokolliert, die App überlebt Neustarts.

## 11. Offen (blockiert den Start nicht)

- Konkrete Geräteliste (Modell, Android-Version, Root ja/nein), dient in Phase 0 als Testmatrix
- Endgültige Wahl des BOINC-Projekts; erst nach dem Kompatibilitätstest auf deinen Geräten
- App-Name und Lizenz (Vorschlag: Apache-2.0 oder GPLv3, abhängig von übernommenem Code)
