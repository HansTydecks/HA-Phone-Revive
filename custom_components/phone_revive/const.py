"""Konstanten für Phone Revive."""

DOMAIN = "phone_revive"

# Objekt-IDs der App, an denen ein Phone-Revive-Gerät erkannt wird bzw. die die Flotte nutzt
MARKER = "charge_request"
KEYS = (
    "charge_request",
    "battery_level",
    "battery_temperature",
    "battery_charging",
    "power_plugged",
    "charge_warning",
    "charge_reason",
    "compute_allowed",
    "compute_running",
    "compute_reason",
    "compute_credit",
    "app_version",
    "update_available",
    "update_install",
    "restart_app",
    "profile",
    "update_url",
    "internet_reachable",
    "mobile_data",
    "screen",
)

# Ordner unter /config/www, aus dem HA die APK ins Heimnetz ausliefert (/local/phone_revive/…)
WWW_DIR = "phone_revive"
