# HA Phone Revive

Alte Android-Smartphones und -Tablets (ab **Android 4.4**) werden Satelliten für Home Assistant:
Wandpanel, Kamera, Sprach-Satellit, Sensor- und Bluetooth-Box oder Rechenknoten.
Eine APK für alle Geräte, ein Einrichtungsassistent, danach läuft alles über Home Assistant.

- **Akkuschutz:** Der Akku bleibt zwischen 20 und 80 %. Die App schaltet das Laden direkt
  (gerootete Geräte) oder über eine smarte Steckdose.
- **Rechnen mit Sonnenstrom:** Scheint die Sonne ordentlich, rechnet das Gerät für ein
  gemeinnütziges Forschungsprojekt (BOINC: Einstein@Home, World Community Grid, …).
  Bei Wärme, leerem Akku oder Bedienung pausiert es von selbst.
- **Nur Heimnetz:** Die Geräte sprechen nur mit Home Assistant und brauchen kein Internet,
  auch nicht für Updates ([docs/SICHERHEIT.md](docs/SICHERHEIT.md)).
- **Satelliten-Funktionen:** Sprachassistent mit Wake-Word auf dem Gerät, Timer, Durchsagen,
  Geräusch-Erkennung (Rauchmelder, Glasbruch, Baby …), Kamera mit Gesichtserkennung und
  Barcode-Scanner, Türkontakt, Hinweise mit Kamerabild und Knöpfen, NFC, SMS, Sprachnachrichten,
  Bluetooth-Proxy, IR.
- **Für ein lokales Sprachmodell:** Werkzeuge wie „Zeig die Haustür im Wohnzimmer“ oder
  „Durchsage im Kinderzimmer“ ([docs/LLM.md](docs/LLM.md)).
- **Zwei Protokolle:** ESPHome-API (HA findet das Gerät automatisch, mit Sprachassistent und
  Bluetooth-Proxy) und MQTT mit Discovery.

## Profile

| Profil | Was das Gerät macht |
|---|---|
| Wandpanel | HA-Dashboard, Bildschirm an bei Annäherung, Sensoren, Lautsprecher |
| Wandpanel mit Kamera | zusätzlich Kamerabild, MJPEG-Stream und Bewegungsmelder |
| Überwachungskamera | Bildschirm aus, Kamera, Bewegung, Geräuschpegel |
| Info-Display | eine feste Ansicht (Dashboard, Lite-Panel oder Bild) |
| Sprach-Satellit | Assist mit Durchsagen und Musik |
| Sensor- und BLE-Box | Bildschirm aus, Bluetooth-Proxy, Sensoren |
| Rechenknoten | nur PV-Rechnen und Akkuschutz |

Das Profil setzt nur die Startwerte. Jede Fähigkeit lässt sich einzeln an- und abwählen, das
Profil auch später in HA wechseln.

## Schnellstart

1. APK aus den [Releases](https://github.com/HansTydecks/HA-Phone-Revive/releases) auf das Gerät
   laden und installieren (Installation aus unbekannten Quellen erlauben).
2. App öffnen. Der Assistent findet Home Assistant, testet die Hardware, fragt, wofür das Gerät
   da ist und in welchem Raum es hängt.
3. **„Automatisch einbinden“** und einmal als HA-Administrator anmelden: das Gerät richtet sich
   selbst in HA ein (verschlüsselt, im richtigen Bereich, Aktionen erlaubt) und schlägt Steckdose
   und PV-Sensor vor. Von Hand geht es auch: „Neu entdeckt: ESPHome“, Schlüssel eingeben,
   Aktionen erlauben.
4. Optional Blueprints importieren (siehe unten).

Ausführlich: [docs/EINRICHTUNG.md](docs/EINRICHTUNG.md) · Alle Entities:
[docs/ENTITIES.md](docs/ENTITIES.md)

## Blueprints für Home Assistant

| Blueprint | Zweck |
|---|---|
| [Akku 20–80 %](ha/blueprints/automation/phone_revive/akku_20_80.yaml) | Steckdose nach „Ladewunsch“ schalten, auch mehrere Geräte an einer Steckdose |
| [PV-Rechnen](ha/blueprints/automation/phone_revive/pv_rechnen.yaml) | Bei Überschuss rechnen, nach Priorität so viele Geräte wie der Überschuss trägt |
| [Bildschirm bei Bewegung](ha/blueprints/automation/phone_revive/bewegung_bildschirm.yaml) | Panel an bei Bewegung, nach Wartezeit aus |
| [Aktionen über MQTT](ha/blueprints/automation/phone_revive/mqtt_aktionen.yaml) | Nur bei MQTT: Aktionswünsche der Geräte ausführen (mit Erlaubt-Liste) |
| [Geräusch melden](ha/blueprints/automation/phone_revive/geraeusch_melden.yaml) | Rauchmelder, Glasbruch, Baby … → Hinweis auf allen Displays und eigene Aktionen |
| [Klingel](ha/blueprints/automation/phone_revive/klingel_popup.yaml) | Kamerabild mit „Öffnen/Ignorieren“ auf den Displays |
| [Barcode → Einkaufsliste](ha/blueprints/automation/phone_revive/barcode_einkaufsliste.yaml) | Packung vor die Kamera halten |
| [Sprachnachricht weiterleiten](ha/blueprints/automation/phone_revive/sprachnachricht_weiterleiten.yaml) | Nachricht im Zielraum abspielen |

Skript-Blueprints für Assist und ein lokales Sprachmodell liegen in
[ha/blueprints/script/phone_revive](ha/blueprints/script/phone_revive) (Hinweis, Kamerabild,
Durchsage, Bildschirm, SMS, Sprachnachricht), siehe [docs/LLM.md](docs/LLM.md).

Importieren: in HA unter **Einstellungen → Automationen → Blueprints → Blueprint importieren**
die GitHub-URL der Datei einfügen.

## Flotten-Übersicht (HACS)

`custom_components/phone_revive` findet alle Phone-Revive-Geräte (ESPHome und MQTT) und zeigt
Sensoren wie *Geräte online*, *Rechnende Geräte* oder *Geräte mit Akku-Warnung*, mit Details
pro Gerät. Aktionen für alle Geräte: Updates installieren (die APK liefert HA im Heimnetz aus), Apps neu
starten, Rechnen erlauben. Dazu Dienste mit Raumnamen: `phone_revive.popup`, `durchsage`,
`bildschirm`, `sms_senden`, `sprachnachricht_aufnehmen`.
In HACS dieses Repository als benutzerdefiniertes Repository (Typ Integration) hinzufügen.

## Aufbau

```
android/core   Plattformunabhängige Logik (JVM): ESPHome-API-Server mit Noise-Verschlüsselung,
               MQTT-Discovery, Akku-Regelung, Root-Ladeschalter, PV-Wächter, BOINC-RPC, Profile
android/app    Android-App: Dienst, Fähigkeiten (Kamera, Sensoren, Assist, BLE, …), Kiosk,
               Lite-Panel, Assistent, Updates
android/demo   Demo-Satellit für den PC (zum Testen mit HA ohne Android-Gerät)
ha/blueprints  Blueprints für Home Assistant
custom_components/phone_revive   HA-Integration für die Flotten-Übersicht
tests/         Integrationstests gegen aioesphomeapi, MQTT und einen echten HA-Kern
tools/         fetch-boinc.sh holt den BOINC-Client für die APK
```

Bauen und Testen: [docs/ENTWICKLUNG.md](docs/ENTWICKLUNG.md) · Geräte-Tests: [docs/TESTPROTOKOLL.md](docs/TESTPROTOKOLL.md) · Plan und Hintergründe:
[docs/PLAN.md](docs/PLAN.md)

## Lizenz

Apache-2.0, siehe [LICENSE](LICENSE). Mitgelieferte Fremdsoftware (BOINC-Client unter LGPL-3.0,
Eclipse Paho, Bouncy Castle) steht in [NOTICE](NOTICE).
