# Entwicklung

## Voraussetzungen

- JDK 17, Android SDK (Plattform 36, Build-Tools 36.0.0), `ANDROID_HOME` gesetzt
- Für die Tests: Python 3.13

## Bauen

```bash
tools/fetch-boinc.sh          # optional: BOINC-Client in die APK (sonst ist PV-Rechnen aus)
cd android
./gradlew :app:assembleRelease    # APK: app/build/outputs/apk/release/app-release.apk
```

- `minSdk 19` (Android 4.4), `targetSdk 28`: bewusst, damit der BOINC-Client ausführbar ist und
  Hintergrunddienste mit Kamera und Mikrofon ohne neuere Einschränkungen laufen. Android 14+
  installiert Apps ab targetSdk 23, das passt.
- Keine AndroidX-Bibliotheken außer multidex; Oberfläche ohne XML-Layouts.
- Eigene Signatur: `-PRELEASE_STORE_FILE=… -PRELEASE_STORE_PASSWORD=… -PRELEASE_KEY_ALIAS=… -PRELEASE_KEY_PASSWORD=…`.
  Ohne diese Angaben wird mit dem mitgelieferten Debug-Schlüssel signiert.

## Tests

```bash
cd android
./gradlew :core:test                               # Unit-Tests
BOINC_BIN=/usr/bin/boinc ./gradlew :core:test      # zusätzlich gegen echten BOINC-Client
./gradlew :app:lintDebug :demo:installDist
cd ..
pip install -r tests/integration/requirements.txt
python tests/integration/test_esphome_api.py       # aioesphomeapi (Klartext, Noise, falscher Schlüssel)
python tests/integration/test_mqtt.py              # Discovery und Befehle über einen Broker
pip install -r tests/integration/requirements-ha.txt
python tests/integration/test_blueprints.py        # Blueprints in einem echten HA-Kern
python tests/integration/test_homeassistant.py     # HA-ESPHome-Integration gegen den Demo-Satelliten
python tests/integration/test_voice.py             # Sprachassistent mit echter Assist-Pipeline
python tests/integration/test_ble.py               # Bluetooth-Proxy gegen die HA-Bluetooth-Integration
python tests/integration/test_ha_setup.py          # Wizard „Automatisch einbinden“ und Updates über HA
python tests/integration/test_ha_tools.py          # Dienste, Skripte als LLM-Werkzeuge, Automations-Blueprints
```

Der Demo-Satellit (`android/demo/build/install/demo/bin/demo [--port 6053] [--psk BASE64] [--mqtt tcp://host:1883]`)
lässt sich auch in ein echtes HA einbinden, um ohne Android-Gerät zu testen.

## Release

Ein Tag `v1.2.3` startet `.github/workflows/release.yml`: APK bauen, signieren (Secrets
`RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`)
und als `phonerevive-1.2.3.apk` veröffentlichen. Die Geräte finden das Update selbst.

## Aufbau der App

- `SatelliteService` (Vordergrund-Dienst) → `Satellite`: Registry, Transporte, Fähigkeiten, Takt alle 30 s
- `capability/*`: je Fähigkeit eine Klasse, registriert ihre Entities in `start()`
- `kiosk/*`: Oberfläche (WebView, Lite-Panel, Bild), `KioskBus` verbindet Dienst und Oberfläche
- `core`: alles, was ohne Android testbar ist (Protokolle, Regelungen)

## Maschinelles Lernen auf alten Geräten

- **Wake-Word:** microWakeWord-Modelle (TFLite, int8) mit einem bitgenauen Nachbau des
  TFLM-Audio-Frontends in Kotlin (`core/voice`), damit die Merkmale genau denen beim Training
  entsprechen.
- **TFLite auf Android 4.4:** Die offizielle Bibliothek braucht Android 5. Mitgeliefert wird
  `libtflite19.so` (TensorFlow Lite 2.16.1, für API 19 nachgepatcht) plus `libtflshim.so`, eine
  kleine C-Schicht ohne JNI-Abhängigkeiten zur Java-Version. `TfLiteLoader` wählt zur Laufzeit.
- **Geräusche:** YAMNet (521 Klassen) für Glasbruch, Baby, Hund …; Rauch- und CO-Melder
  zusätzlich ohne KI über Goertzel-Filter und das genormte T3/T4-Tonmuster.
- **Kamera:** Gesichter über `android.media.FaceDetector` bzw. die Kamera-Hardware, Barcodes mit ZXing.

## Test auf Gerät oder Emulator

```bash
adb forward tcp:16053 tcp:6053 && adb forward tcp:18080 tcp:8080
python tests/integration/test_android_device.py 127.0.0.1 16053 <ESPHome-Schlüssel> [emulator-5554]
```

Für den Wizard gegen ein HA auf dem Rechner: der Emulator erreicht den Rechner unter
`10.0.2.2`; damit HA umgekehrt das Gerät unter `10.0.2.15` findet, `adb forward tcp:6053 tcp:6053`
und `iptables -t nat -A OUTPUT -d 10.0.2.15 -p tcp --dport 6053 -j DNAT --to-destination 127.0.0.1:6053`
(mit `sysctl net.ipv4.conf.all.route_localnet=1`).

Startet einen HA-Kern, richtet das Gerät über die ESPHome-Integration ein und prüft Bildschirm,
Kamera, Stream, Sensoren, Akkuschutz mit Steckdose und die Flotten-Integration. Mit
Emulator-Seriennummer verstellt es Akku und Lichtsensor über die Emulator-Konsole. Emulatoren
ohne KVM: `ANDROID_I_WANT_MY_TCG=yes emulator -avd … -accel off -no-window`. Ergebnisse:
[TESTPROTOKOLL.md](TESTPROTOKOLL.md).

## Grenzen der Tests

Im Emulator zusätzlich:

```sh
# Root-Laden mit Test-su und nachgebautem Ladeschalter (Emulator mit -writable-system starten)
python tests/integration/test_root_charge.py emulator-5554 <ESPHome-Schlüssel>
# Dauerlauf: Neuverbindungen, Akku auf und ab, Speicher/Threads/Handles als CSV
python tests/integration/soak_android.py emulator-5554 <ESPHome-Schlüssel> 60 soak.csv --emu
```

Welcher Root-Schalter auf einem Modell wirkt, IR, BLE-Funk, Wärme im 48-Stunden-Dauerlauf und
BOINC mit angemeldetem Projekt lassen sich nur auf echten Geräten prüfen. `test_voice.py
--device`, `test_ble.py --device` und `soak_android.py` (ohne `--emu`) laufen auch gegen ein
echtes Gerät.
