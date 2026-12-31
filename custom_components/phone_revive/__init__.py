"""Phone Revive: Übersicht und Steuerung aller alten Geräte, die als Satelliten laufen."""

from __future__ import annotations

import voluptuous as vol

from homeassistant.config_entries import ConfigEntry
from homeassistant.const import Platform
from homeassistant.core import HomeAssistant, ServiceCall
from homeassistant.helpers import config_validation as cv

from .actions import ACTIONS, async_register_actions
from .const import DOMAIN, WWW_DIR
from .fleet import find_devices
from .updates import publish_update

PLATFORMS = [Platform.SENSOR]


async def async_setup_entry(hass: HomeAssistant, entry: ConfigEntry) -> bool:
    """Sensoren anlegen und Aktionen für die ganze Flotte registrieren."""
    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)

    async def press_all(key: str) -> None:
        targets = [d.entities[key] for d in find_devices(hass) if key in d.entities]
        if targets:
            await hass.services.async_call("button", "press", {"entity_id": targets}, blocking=True)

    async def update_all(call: ServiceCall) -> None:
        """Update auf allen Geräten installieren, für die eines verfügbar ist."""
        targets = []
        for d in find_devices(hass):
            avail = d.entities.get("update_available")
            if "update_install" in d.entities and (call.data.get("force") or (avail and hass.states.is_state(avail, "on"))):
                targets.append(d.entities["update_install"])
        if targets:
            await hass.services.async_call("button", "press", {"entity_id": targets}, blocking=True)

    async def restart_all(call: ServiceCall) -> None:
        await press_all("restart_app")

    async def set_compute(call: ServiceCall) -> None:
        targets = [d.entities["compute_allowed"] for d in find_devices(hass) if "compute_allowed" in d.entities]
        if targets:
            service = "turn_on" if call.data["allowed"] else "turn_off"
            await hass.services.async_call("switch", service, {"entity_id": targets}, blocking=True)

    async def publish(call: ServiceCall) -> None:
        url = await publish_update(hass, call.data["apk"], call.data.get("version"), call.data.get("base_url"))
        targets = [d.entities["update_url"] for d in find_devices(hass) if "update_url" in d.entities]
        if targets:
            await hass.services.async_call("text", "set_value", {"entity_id": targets, "value": url}, blocking=True)
        if call.data.get("install"):
            await hass.services.async_call(DOMAIN, "update_all", {"force": False}, blocking=False)

    hass.services.async_register(DOMAIN, "publish_update", publish, vol.Schema({
        vol.Required("apk"): cv.string,
        vol.Optional("version"): cv.string,
        vol.Optional("base_url"): cv.string,
        vol.Optional("install", default=False): cv.boolean,
    }))
    hass.services.async_register(DOMAIN, "update_all", update_all, vol.Schema({vol.Optional("force", default=False): cv.boolean}))
    hass.services.async_register(DOMAIN, "restart_all", restart_all)
    hass.services.async_register(DOMAIN, "set_compute_allowed", set_compute, vol.Schema({vol.Required("allowed"): cv.boolean}))
    # Popup, Durchsage, Bildschirm, SMS, Sprachnachricht: nach Raum oder Gerät, auch als Werkzeuge für ein Sprachmodell
    async_register_actions(hass)
    return True


async def async_unload_entry(hass: HomeAssistant, entry: ConfigEntry) -> bool:
    for service in ("update_all", "restart_all", "set_compute_allowed", "publish_update", *ACTIONS):
        hass.services.async_remove(DOMAIN, service)
    return await hass.config_entries.async_unload_platforms(entry, PLATFORMS)
