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
