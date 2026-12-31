# Entities

Welche Entities ein Gerät hat, hängt von Profil, gewählten Fähigkeiten und der Hardware ab.
Die IDs in HA entstehen aus dem Gerätenamen und dem Anzeigenamen, z. B.
`binary_sensor.flur_panel_ladewunsch`. Unter MQTT ist die Objekt-ID die erste Spalte.

## Immer

| Objekt-ID | Name | Typ |
|---|---|---|
| battery_level | Akkustand | sensor (%) |
| battery_temperature | Akkutemperatur | sensor (°C) |
| battery_voltage | Akkuspannung | sensor (V, Diagnose) |
| battery_health | Akkuzustand | Text (Diagnose) |
| power_plugged | Netzteil | binary_sensor |
| battery_charging | Lädt | binary_sensor |
| charge_request | Ladewunsch | binary_sensor: für Steckdose/Blueprint |
| charge_reason | Ladesteuerung | Text: warum geladen wird oder nicht |
| charge_warning | Akku-Warnung | Text: Temperatur, Steckdose reagiert nicht |
| charge_method | Lademethode | Text: Root, Steckdose, Blueprint |
| charge_lower / charge_upper | Untergrenze / Obergrenze | number (%) |
| charge_mode | Lademodus | select: Bereich, Solar, Netzbetrieb |
| charge_plug_entity | Steckdose (Entity-ID) | text |
| charge_detect_root | Root-Ladeschalter suchen | button (nur mit Root) |
| profile | Profil | select: Profil wechseln (App startet neu) |
| app_version, android_version, ip_address, wifi_signal, uptime, memory_free, last_crash, kiosk_mode | Diagnose | sensor/Text |
| restart_app / reboot | App / Gerät neu starten | button (Neustart: Device Owner ab Android 7 oder Root) |
| update_available, latest_version, update_install, update_url | Updates | |
| flashlight | Taschenlampe | light (falls Blitz vorhanden) |

## Bildschirm und Dashboard

| Objekt-ID | Name | Typ |
|---|---|---|
| screen | Bildschirm | light: an/aus, Helligkeit |
| screen_lock_when_off | Bildschirm aus sperrt Gerät | switch (aus = nur abdunkeln, Kamera läuft weiter) |
| screen_timeout | Bildschirm-Timeout | number (s, 0 = nie) |
| in_use | Wird bedient | binary_sensor |
| dashboard_url, display_mode, panel_entities, image_url | Anzeige | text/select |
| reload | Dashboard neu laden | button |

## Sensoren

| Objekt-ID | Name |
|---|---|
| illuminance | Helligkeit (lx) |
| proximity, wake_on_proximity | Annäherung, Bildschirm bei Annäherung an |
| pressure | Luftdruck (hPa) |
| vibration, vibration_level, vibration_threshold | Erschütterung (z. B. Waschmaschine fertig) |

## Kamera

| Objekt-ID | Name |
|---|---|
| camera | Kamera (Bild, bei MQTT alle 10 s) |
| camera_enabled, camera_facing, camera_rotation, camera_fps, camera_quality | Einstellungen |
| camera_stream_url, camera_clients, camera_token | MJPEG-Stream, Zugriffsschutz (Token) |
| motion, motion_sensitivity, wake_on_motion | Bewegungsmelder |

## Audio und Sprache

| Objekt-ID | Name |
|---|---|
| media_player | Lautsprecher (nur ESPHome) |
| say | Sprachausgabe (Text eingeben → wird vorgelesen) |
| media_url, media_stop, volume | Wiedergabe |
| sound_level, sound_peak, loud_noise, loud_threshold | Geräuschpegel |
| assist_start, assist_continuous, assist_listening, assist_text, assist_response | Sprachassistent (nur ESPHome) |
| ble_scanning, ble_seen, ble_status | Bluetooth-Proxy (nur ESPHome); Status nennt z. B. „Bluetooth aus“ oder „Standort aus“ |
| ir_send | IR senden („38000:9000,4500,…“ oder Pronto-Hex); bei ESPHome auch als Aktion `esphome.<gerät>_ir_senden` |

## PV-Rechnen

| Objekt-ID | Name |
|---|---|
| pv_entity, pv_invert | Überschuss-Sensor, Vorzeichen |
| pv_start_w, pv_stop_w, pv_start_min, pv_stop_min | Schwellen und Verzögerungen |
| pv_surplus, pv_power | Überschuss erkannt, aktueller Wert |
| compute_mode | Rechenmodus: Aus, Bei PV-Überschuss, Immer |
| compute_allowed | Rechnen erlaubt (für den Blueprint) |
| compute_cpu, compute_max_temp | CPU-Anteil, Temperaturgrenze |
| compute_project, compute_account_key | BOINC-Projekt und Konto-Schlüssel |
| compute_running, compute_reason, compute_tasks, compute_progress, compute_credit | Status |

## Sprachassistent und Timer (nur ESPHome)

| Objekt-ID | Name |
|---|---|
| assist_wake, assist_beep | Wake-Word (auf dem Gerät: Okay Nabu, Hey Jarvis, Alexa, Hey Mycroft), Signalton |
| mic_effects, mic_gain | Mikrofon-Filter (Echo, Rauschen), Verstärkung |
| timer_remaining, timers, timer_event, alarm_stop | Timer per Sprache: Restzeit, Liste, Ereignis, Klingeln stoppen |

## Geräusche (alles auf dem Gerät)

| Objekt-ID | Name |
|---|---|
| smoke_alarm_heard, co_alarm_heard | Rauchmelder-/CO-Melder-Alarm hörbar (Ton-Muster T3/T4, läuft immer) |
| sound_glasbruch, sound_baby, sound_hund | Glasbruch, Baby weint, Hund bellt |
| sound_event, sound_last | Ereignis mit der Art, zuletzt gehört |
| sound_ai, sound_sensitivity | KI-Erkennung (YAMNet) an/aus, Empfindlichkeit |

## Kamera: Gesichter und Barcodes

| Objekt-ID | Name |
|---|---|
| presence, faces, presence_enabled, presence_hold, wake_on_face | Anwesenheit über Gesichtserkennung, Bildschirm bei Gesicht an |
| barcode, barcode_scanned, barcode_enabled | Barcode-Scanner (Strichcode, QR) |

## Bedienung, Tür, Funk

| Objekt-ID | Name |
|---|---|
| gesture, volume_keys_to_ha | Tasten und Gesten als Ereignis (taste_lauter/leiser, doppeltipp, langdruck, wischen_links/rechts, schuetteln, winken) |
| popup_answer | Antwort auf den letzten Hinweis |
| door, door_field, door_calibrate, door_threshold, door_calibrated | Türkontakt über den Magnetsensor (Magnet an die Tür, Tür zu, kalibrieren) |
| nfc_tag | Letzter NFC-Tag (zusätzlich als HA-Tag, für Tag-Automationen) |
| sms_allowed, sms_last, sms_sent | SMS-Gateway: erlaubte Nummern, letzte SMS, Zähler |
| intercom_record, intercom_recording, intercom_last | Sprachnachricht aufnehmen, Adresse der letzten Nachricht (1 h im Heimnetz) |

## Sicherheit (immer)

| Objekt-ID | Name |
|---|---|
| internet_reachable | Internet erreichbar (sollte aus sein, siehe [SICHERHEIT.md](SICHERHEIT.md)) |
| mobile_data | Mobile Daten aktiv |
| internet_check | Internet-Sperre alle 15 min prüfen |
| clock_offset, set_clock | Uhr-Abweichung zu HA, Uhr nach HA stellen (Device Owner oder Root) |

## Aktionen (ESPHome: `esphome.<knoten>_<aktion>`)

Bequemer über die Integration Phone Revive (`phone_revive.popup` usw. mit Raumnamen, siehe [LLM.md](LLM.md)).

| Aktion | Felder |
|---|---|
| popup | titel, text, bild_url, knoepfe (bis 4, durch Komma), dauer (s), bild_intervall (s), ton, id |
| popup_schliessen | id |
| sms_senden | nummer, text (nur an erlaubte Nummern) |
| sprachnachricht | sekunden, ziel |
| ir_senden | frequenz, muster |
| update_installieren | apk_url, version |

## Ereignisse

Alle mit `device_id` (von HA) und `device` (Knotenname).

| Ereignis | Daten |
|---|---|
| esphome.phone_revive_sound | type (rauchmelder, co_melder, glasbruch, baby, hund, katze, klingel, klopfen, schrei, sirene, alarm, telefon, wasser), label, score |
| esphome.phone_revive_barcode | code, format, type |
| esphome.phone_revive_door | state (offen, zu) |
| esphome.phone_revive_gesture | gesture |
| esphome.phone_revive_popup | id, button, answered |
| esphome.phone_revive_nfc | tag_id (außerdem als HA-Tag) |
| esphome.phone_revive_sms | from, text, allowed |
| esphome.phone_revive_voice_message | url, seconds, target |
