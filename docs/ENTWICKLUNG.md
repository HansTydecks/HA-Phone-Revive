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

## Noch nicht auf echten Geräten erprobt

Die Protokolle und die Logik sind gegen Home Assistant, aioesphomeapi, MQTT und BOINC getestet.
Die Android-Teile (Kamera, Sensoren, Mikrofon, BLE, Root-Ladeschalter, Device Owner) sind
gebaut und durch Lint geprüft, aber noch nicht auf Geräten der Testmatrix gelaufen.
