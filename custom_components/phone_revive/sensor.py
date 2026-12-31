"""Flotten-Sensoren: Anzahl Geräte, online, rechnend, mit Akku-Warnung, Ladewunsch."""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

from homeassistant.components.sensor import SensorEntity, SensorStateClass
from homeassistant.config_entries import ConfigEntry
from homeassistant.core import Event, HomeAssistant, callback
from homeassistant.helpers import entity_registry as er
from homeassistant.helpers.entity_platform import AddEntitiesCallback
from homeassistant.helpers.event import async_track_state_change_event

from .const import DOMAIN
from .fleet import FleetDevice, find_devices

UNAVAILABLE = ("unavailable", "unknown", None)


def _state(hass: HomeAssistant, entity_id: str | None) -> str | None:
    if not entity_id:
        return None
    st = hass.states.get(entity_id)
    return st.state if st else None


def _online(hass: HomeAssistant, d: FleetDevice) -> bool:
    return _state(hass, d.entities.get("charge_request")) not in UNAVAILABLE


def _float(v: str | None) -> float | None:
    try:
        return float(v)  # type: ignore[arg-type]
    except (TypeError, ValueError):
        return None


SENSORS: dict[str, tuple[str, str, Callable[[HomeAssistant, FleetDevice], bool]]] = {
    "devices": ("Geräte", "mdi:cellphone-link", lambda h, d: True),
    "online": ("Geräte online", "mdi:lan-connect", _online),
    "computing": ("Rechnende Geräte", "mdi:solar-power-variant", lambda h, d: _state(h, d.entities.get("compute_running")) == "on"),
    "charging_wanted": ("Geräte mit Ladewunsch", "mdi:power-plug-battery", lambda h, d: _state(h, d.entities.get("charge_request")) == "on"),
    "warnings": ("Geräte mit Akku-Warnung", "mdi:battery-alert", lambda h, d: (_state(h, d.entities.get("charge_warning")) or "") not in ("", *UNAVAILABLE)),
    "updates": ("Geräte mit Update", "mdi:update", lambda h, d: _state(h, d.entities.get("update_available")) == "on"),
    # Sicherheit: Die Geräte sollen nur im Heimnetz hängen
    "internet": ("Geräte mit Internet-Zugang", "mdi:web-off",
                 lambda h, d: _state(h, d.entities.get("internet_reachable")) == "on" or _state(h, d.entities.get("mobile_data")) == "on"),
}


async def async_setup_entry(hass: HomeAssistant, entry: ConfigEntry, async_add_entities: AddEntitiesCallback) -> None:
    async_add_entities([FleetSensor(key, *spec) for key, spec in SENSORS.items()])


class FleetSensor(SensorEntity):
    """Zählt Geräte, auf die eine Bedingung zutrifft; Details als Attribute."""

    _attr_should_poll = False
    _attr_state_class = SensorStateClass.MEASUREMENT
    _attr_native_unit_of_measurement = "Geräte"

    def __init__(self, key: str, name: str, icon: str, predicate: Callable[[HomeAssistant, FleetDevice], bool]) -> None:
        self._key = key
        self._predicate = predicate
        self._attr_name = f"Phone Revive {name}"
        self._attr_icon = icon
        self._attr_unique_id = f"{DOMAIN}_{key}"
        self._unsub_states: Callable[[], None] | None = None
        self._devices: list[FleetDevice] = []

    async def async_added_to_hass(self) -> None:
        self._rebuild()
        self.async_on_remove(self.hass.bus.async_listen(er.EVENT_ENTITY_REGISTRY_UPDATED, self._registry_changed))
        self.async_on_remove(self._unsubscribe)

    @callback
    def _unsubscribe(self) -> None:
        if self._unsub_states:
            self._unsub_states()
            self._unsub_states = None

    @callback
    def _registry_changed(self, event: Event) -> None:
        self._rebuild()

    @callback
    def _rebuild(self) -> None:
        self._unsubscribe()
        self._devices = find_devices(self.hass)
        tracked = [e for d in self._devices for e in d.entities.values()]
        if tracked:
            self._unsub_states = async_track_state_change_event(self.hass, tracked, self._state_changed)
        self._recalculate()
        self.async_write_ha_state()

    @callback
    def _state_changed(self, event: Event) -> None:
        self._recalculate()
        self.async_write_ha_state()

    @callback
    def _recalculate(self) -> None:
        hass = self.hass
        matching = [d for d in self._devices if self._predicate(hass, d)]
        self._attr_native_value = len(matching)
        attrs: dict[str, Any] = {}
        for d in matching:
            info: dict[str, Any] = {"online": _online(hass, d)}
            if (lvl := _float(_state(hass, d.entities.get("battery_level")))) is not None:
                info["akku"] = lvl
            if (t := _float(_state(hass, d.entities.get("battery_temperature")))) is not None:
                info["temperatur"] = t
            for key, label in (("charge_request", "ladewunsch"), ("compute_running", "rechnet"), ("charge_warning", "warnung"),
                               ("compute_reason", "rechenstatus"), ("app_version", "version"), ("profile", "profil")):
                v = _state(hass, d.entities.get(key))
                if v not in UNAVAILABLE and v != "":
                    info[label] = v
            attrs[d.name] = info
        if self._key == "computing":
            credits = [_float(_state(hass, d.entities.get("compute_credit"))) for d in self._devices]
            attrs["credits_gesamt"] = round(sum(c for c in credits if c is not None), 1)
        self._attr_extra_state_attributes = attrs
