"""Findet alle Phone-Revive-Geräte in HA (ESPHome und MQTT) über das Entity-Register."""

from __future__ import annotations

from dataclasses import dataclass, field

from homeassistant.core import HomeAssistant
from homeassistant.helpers import device_registry as dr, entity_registry as er

from .const import KEYS, MARKER

PLATFORMS_SUPPORTED = ("esphome", "mqtt")


@dataclass
class FleetDevice:
    """Ein Gerät mit den Entities, die die Flotte braucht (Schlüssel = Objekt-ID der App)."""

    device_id: str
    name: str
    entities: dict[str, str] = field(default_factory=dict)


def _key_for(unique_id: str) -> str | None:
    # ESPHome: "<mac>-<domain>-<objekt_id>", MQTT: "<node>_<objekt_id>"
    for key in KEYS:
        if unique_id.endswith("-" + key) or unique_id.endswith("_" + key):
            return key
    return None


def find_devices(hass: HomeAssistant) -> list[FleetDevice]:
    """Alle Geräte, die eine Entity "Ladewunsch" der App haben."""
    ent_reg = er.async_get(hass)
    dev_reg = dr.async_get(hass)
    by_device: dict[str, FleetDevice] = {}
    marker_devices: set[str] = set()
    for entry in ent_reg.entities.values():
        if entry.platform not in PLATFORMS_SUPPORTED or not entry.device_id or entry.disabled_by:
            continue
        key = _key_for(entry.unique_id)
        if key is None:
            continue
        dev = by_device.get(entry.device_id)
        if dev is None:
            device = dev_reg.async_get(entry.device_id)
            name = (device.name_by_user or device.name) if device else entry.device_id
            dev = by_device[entry.device_id] = FleetDevice(entry.device_id, name or entry.device_id)
        # Bei "battery_level" usw. nicht von ähnlich endenden IDs verwirren lassen: erste Zuordnung gewinnt
        dev.entities.setdefault(key, entry.entity_id)
        if key == MARKER:
            marker_devices.add(entry.device_id)
    return sorted((d for d in by_device.values() if d.device_id in marker_devices), key=lambda d: d.name.lower())
