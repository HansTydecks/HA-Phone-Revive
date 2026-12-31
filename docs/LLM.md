# Phone Revive mit einem lokalen Sprachmodell

Läuft auf dem HA-Server ein kleines Sprachmodell mit Tool-Calling (z. B. über die Integration
**Ollama** oder **OpenAI-kompatibel** auf einen lokalen Server), kann der Assistent die Phone-Revive-Geräte
als **Werkzeuge** benutzen. Alles bleibt im Heimnetz: die Geräte sprechen nur mit HA, HA mit dem Modell.

Beispiele, die damit gehen:

- „Zeig mir die Haustür auf dem Panel im Wohnzimmer.“
- „Sag im Kinderzimmer: Abendessen ist fertig.“
- „Schreib in der Küche aufs Display: Kuchen um 15:40 raus.“
- „Mach das Display im Flur aus.“
- „Schick mir eine SMS, dass die Waschmaschine fertig ist.“
- „Ich möchte eine Sprachnachricht ans Kinderzimmer schicken.“

## Einrichten (5 Minuten)

1. **Integration Phone Revive** installieren (HACS, benutzerdefiniertes Repository oder
   `custom_components/phone_revive` nach `/config/custom_components` kopieren) und hinzufügen.
   Sie bringt die Dienste mit, die die Werkzeuge nutzen.
2. **Blueprints importieren**: den Ordner `ha/blueprints/script/phone_revive` nach
   `/config/blueprints/script/phone_revive` kopieren (für die Automationen entsprechend
   `ha/blueprints/automation/phone_revive`).
3. Unter *Einstellungen → Automationen & Szenen → Blueprints* aus jedem Skript-Blueprint ein
   Skript anlegen. Kurze, klare Namen helfen dem Modell: „Hinweis zeigen“, „Kamera zeigen“,
   „Durchsage“, „Bildschirm“, „SMS senden“, „Sprachnachricht aufnehmen“.
4. Jedes Skript für Assist freigeben: *Einstellungen → Sprachassistenten → Entitäten freigeben*.
5. Im Sprachassistenten den Gesprächsagenten mit dem lokalen Modell wählen und
   **„Home Assistant steuern“ (Assist-API)** einschalten.
6. Die Geräte in HA den richtigen **Bereichen** zuordnen (der Wizard macht das beim
   automatischen Einbinden). Die Werkzeuge suchen Geräte über den Raumnamen.

Die Phone-Revive-Geräte selbst sind schon Assist-Satelliten mit Wake-Word auf dem Gerät:
was dort gesagt wird, geht an die Pipeline mit dem Sprachmodell, die Antwort kommt als Sprache
zurück, und laufende Gespräche erscheinen auf dem Display.

## Die Werkzeuge

| Skript-Blueprint | Felder für das Modell | Was passiert |
|---|---|---|
| `hinweis_zeigen` | `text`, `titel`, `raum`, `knoepfe` | Hinweis auf dem Display, mit Gong; Antwortknöpfe kommen als Ereignis `esphome.phone_revive_popup` zurück |
| `kamera_zeigen` | `kamera`, `raum` | Live-Bild (alle 2 s neu) über den Kamera-Proxy von HA |
| `durchsage` | `nachricht`, `raum` | Durchsage über die Assist-Satelliten im Raum |
| `bildschirm` | `an`, `raum`, `helligkeit` | Bildschirm an oder aus |
| `sms_senden` | `text` | SMS über ein Gerät mit SIM, nur an Nummern der Erlaubt-Liste am Gerät |
| `sprachnachricht_aufnehmen` | `ziel`, `raum` | Aufnahme am Gerät; mit dem Blueprint *Sprachnachricht weiterleiten* wird sie im Zielraum abgespielt |

Raumnamen dürfen ungenau sein („in der Küche“, „kueche“); Aliase der Bereiche zählen auch.
Ist der Raum unbekannt, bekommt das Modell eine Fehlermeldung mit der Liste der Räume und kann
nachfragen. Jedes Werkzeug antwortet mit den Geräten, die erreicht wurden.

Die Dienste lassen sich auch direkt in Automationen nutzen:

```yaml
action: phone_revive.popup
data:
  raum: Küche, Flur
  titel: Waschmaschine
  text: Fertig, bitte ausräumen
  knoepfe: Erledigt, Später
  ton: true
```

## Automationen, die gut dazu passen

| Blueprint | Wofür |
|---|---|
| `geraeusch_melden` | Rauchmelder, CO-Melder, Glasbruch, Baby, Hund … (Erkennung auf dem Gerät) → Hinweis auf allen Displays und eigene Aktionen |
| `klingel_popup` | Klingel → Kamerabild mit „Öffnen/Ignorieren“ auf den Displays, „Öffnen“ startet den Türöffner |
| `barcode_einkaufsliste` | Packung vor die Kamera → To-do-Liste; bekannte Barcodes mit Namen, ohne Internet |
| `sprachnachricht_weiterleiten` | aufgenommene Sprachnachricht im Zielraum abspielen |

## Weitere Ideen für ein smartes Haus

- **Raumerkennung mit Bermuda:** Die Geräte sind Bluetooth-Proxys. Mit der HACS-Integration
  *Bermuda BLE Trilateration* weiß HA, in welchem Raum Handy oder Uhr gerade sind. Das Modell kann
  dann „sag es Anna“ in den richtigen Raum schicken (Werkzeug `durchsage` mit ihrem Raum).
- **Music Assistant:** Jedes Gerät ist ein Media-Player. Music Assistant spielt Musik oder
  Radio darauf, auch synchron in mehreren Räumen; Durchsagen senken die Musik ab.
- **Kontext für das Modell:** Geräusch-Ereignisse, Türkontakt, Anwesenheit (Gesicht/Bewegung),
  Lichtsensor und Raumlautstärke sind normale Entities. Freigegeben kann das Modell Fragen
  beantworten wie „War jemand an der Haustür?“ oder „Ist es im Kinderzimmer ruhig?“.
- **Rückfragen auf dem Display:** Mit `knoepfe` stellt eine Automation eine Frage („Licht im Keller
  ist noch an. Ausschalten?“) und reagiert auf das Ereignis `esphome.phone_revive_popup`.

## Sicherheit

- Werkzeuge mit Wirkung nach außen (SMS) sind auf die Erlaubt-Liste am Gerät begrenzt
  (Entity „SMS-Nummern (Freigabe)“). Ohne Eintrag verschickt das Gerät nichts.
- Nur freigegebene Skripte sind für das Modell sichtbar. Türöffner und Alarmanlage gehören nicht
  direkt in die Freigabe; im Klingel-Blueprint löst sie ein Mensch per Knopf aus.
- Die Geräte brauchen kein Internet (siehe [SICHERHEIT.md](SICHERHEIT.md)). Kamerabilder und
  Sprachnachrichten bleiben im Heimnetz.
