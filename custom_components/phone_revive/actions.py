"""Dienste, mit denen HA (und ein lokales Sprachmodell über Skripte) die Geräte ansprechen.

Ziele werden über Raum- oder Gerätenamen gewählt („Küche“, „Flur Panel“), damit ein Sprachmodell
sie ohne IDs nutzen kann. Intern ruft jeder Dienst die ESPHome-Aktion des Geräts auf
(esphome.<knoten>_popup usw.). Jeder Dienst antwortet, welche Geräte erreicht wurden.
"""

from __future__ import annotations

import logging
from typing import Any

import voluptuous as vol

from homeassistant.core import HomeAssistant, ServiceCall, ServiceResponse, SupportsResponse
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers import area_registry as ar, config_validation as cv, device_registry as dr
from homeassistant.helpers.network import NoURLAvailableError, get_url

from .const import DOMAIN
from .fleet import FleetDevice, find_devices

_LOGGER = logging.getLogger(__name__)

TARGET_SCHEMA = {
    vol.Optional("raum"): vol.Any(cv.string, [cv.string]),
    vol.Optional("geraet"): vol.Any(cv.string, [cv.string]),
}


def _norm(s: str) -> str:
    return " ".join(s.lower().replace("ß", "ss").split())


def _as_list(v: Any) -> list[str]:
    if v is None:
        return []
    items = v if isinstance(v, list) else str(v).replace(";", ",").split(",")
    return [str(i).strip() for i in items if str(i).strip()]


def _area_ids(hass: HomeAssistant, names: list[str]) -> set[str]:
    """Bereiche nach ID, Name oder Alias, ohne Groß-/Kleinschreibung."""
    reg = ar.async_get(hass)
    found: set[str] = set()
    for n in names:
        if reg.async_get_area(n):
            found.add(n)
            continue
        hit = [a for a in reg.async_list_areas() if _norm(a.name) == _norm(n) or any(_norm(x) == _norm(n) for x in a.aliases)]
        if not hit:  # „in der Küche“, „Kueche“ …
            hit = [a for a in reg.async_list_areas() if _norm(a.name) in _norm(n) or _norm(n) in _norm(a.name)]
        found.update(a.id for a in hit)
        if not hit:
            raise HomeAssistantError(f"Raum „{n}“ gibt es nicht. Räume: {', '.join(sorted(a.name for a in reg.async_list_areas()))}")
    return found


def resolve_targets(hass: HomeAssistant, data: dict[str, Any], need: str | None = None) -> list[tuple[FleetDevice, str]]:
    """Geräte (mit ESPHome-Knotennamen) zu raum/geraet; ohne Angabe alle. need: nur Geräte mit dieser Aktion."""
    dev_reg = dr.async_get(hass)
    devices = find_devices(hass)
    rooms = _as_list(data.get("raum"))
    names = _as_list(data.get("geraet"))
    if rooms:
        areas = _area_ids(hass, rooms)
        devices = [d for d in devices if (dev_reg.async_get(d.device_id) or None) and dev_reg.async_get(d.device_id).area_id in areas]
    if names:
        wanted = {_norm(n) for n in names}
        devices = [d for d in devices if d.device_id in names or _norm(d.name) in wanted or any(w in _norm(d.name) for w in wanted)]
    result = []
    for d in devices:
        node = _node_name(hass, d.device_id)
        if node is None:
            continue
        if need and not hass.services.has_service("esphome", f"{node}_{need}"):
            continue
        result.append((d, node))
    if not result:
        what = " / ".join(rooms + names) or "alle"
        raise HomeAssistantError(f"Kein passendes Phone-Revive-Gerät gefunden ({what})" + (f" mit der Funktion {need}" if need else ""))
    return result


def _node_name(hass: HomeAssistant, device_id: str) -> str | None:
    device = dr.async_get(hass).async_get(device_id)
    if device is None:
        return None
    for entry_id in device.config_entries:
        entry = hass.config_entries.async_get_entry(entry_id)
        if entry and entry.domain == "esphome" and entry.data.get("device_name"):
            return str(entry.data["device_name"]).replace("-", "_")
    return None


def _base_url(hass: HomeAssistant) -> str:
    try:
        return get_url(hass, allow_external=False, allow_cloud=False)
    except NoURLAvailableError:
        return ""


def _camera_url(hass: HomeAssistant, camera: str) -> str:
    """Kamerabild über HA im Heimnetz: /api/camera_proxy/<entity>?token=…"""
    entity_id = camera if "." in camera else None
    if entity_id is None:  # Name statt Entity-ID
        wanted = _norm(camera)
        for st in hass.states.async_all("camera"):
            if _norm(st.name) == wanted or wanted in _norm(st.name):
                entity_id = st.entity_id
                break
    st = hass.states.get(entity_id) if entity_id else None
    if st is None:
        raise HomeAssistantError(f"Kamera „{camera}“ nicht gefunden")
    token = st.attributes.get("access_token", "")
    return f"{_base_url(hass)}/api/camera_proxy/{st.entity_id}?token={token}"


async def _call_each(hass: HomeAssistant, targets: list[tuple[FleetDevice, str]], action: str, payload: dict[str, Any]) -> ServiceResponse:
    reached, failed = [], []
    for dev, node in targets:
        try:
            await hass.services.async_call("esphome", f"{node}_{action}", payload, blocking=True)
            reached.append(dev.name)
        except Exception as err:  # noqa: BLE001 - ein Gerät soll die anderen nicht aufhalten
            _LOGGER.warning("%s an %s fehlgeschlagen: %s", action, dev.name, err)
            failed.append(dev.name)
    return {"erreicht": reached, "fehlgeschlagen": failed}


def async_register_actions(hass: HomeAssistant) -> None:
    async def popup(call: ServiceCall) -> ServiceResponse:
        d = call.data
        image = d.get("bild_url", "")
        if d.get("kamera"):
            image = _camera_url(hass, d["kamera"])
        elif image.startswith("/"):
            image = _base_url(hass) + image
        payload = {
            "titel": d.get("titel", ""),
            "text": d.get("text", ""),
            "bild_url": image,
            "knoepfe": ",".join(_as_list(d.get("knoepfe"))),
            "dauer": int(d.get("dauer", 60)),
            "bild_intervall": int(d.get("bild_intervall", 2 if d.get("kamera") else 0)),
            "ton": bool(d.get("ton", False)),
            "id": d.get("id", ""),
        }
        return await _call_each(hass, resolve_targets(hass, d, "popup"), "popup", payload)

    async def popup_close(call: ServiceCall) -> ServiceResponse:
        return await _call_each(hass, resolve_targets(hass, call.data, "popup_schliessen"), "popup_schliessen", {"id": call.data.get("id", "")})

    async def sms(call: ServiceCall) -> ServiceResponse:
        # Nur ein Gerät verschickt die SMS; die Liste erlaubter Nummern prüft das Gerät selbst
        targets = resolve_targets(hass, call.data, "sms_senden")[:1]
        return await _call_each(hass, targets, "sms_senden", {"nummer": call.data.get("nummer", ""), "text": call.data["text"]})

    async def record(call: ServiceCall) -> ServiceResponse:
        targets = resolve_targets(hass, call.data, "sprachnachricht")
        return await _call_each(hass, targets, "sprachnachricht", {"sekunden": int(call.data.get("sekunden", 15)), "ziel": call.data.get("ziel", "")})

    async def screen(call: ServiceCall) -> ServiceResponse:
        targets = resolve_targets(hass, call.data)
        lights = [d.entities["screen"] for d, _ in targets if "screen" in d.entities]
        if not lights:
            raise HomeAssistantError("Diese Geräte haben keine Bildschirmsteuerung")
        if call.data["an"]:
            extra = {"brightness_pct": call.data["helligkeit"]} if call.data.get("helligkeit") else {}
            await hass.services.async_call("light", "turn_on", {"entity_id": lights, **extra}, blocking=True)
        else:
            await hass.services.async_call("light", "turn_off", {"entity_id": lights}, blocking=True)
        return {"erreicht": [d.name for d, _ in targets if "screen" in d.entities], "fehlgeschlagen": []}

    async def announce(call: ServiceCall) -> ServiceResponse:
        targets = resolve_targets(hass, call.data)
        await hass.services.async_call("assist_satellite", "announce",
                                       {"message": call.data["nachricht"], "preannounce": call.data.get("gong", True)},
                                       target={"device_id": [d.device_id for d, _ in targets]}, blocking=True)
        return {"erreicht": [d.name for d, _ in targets], "fehlgeschlagen": []}

    opt = SupportsResponse.OPTIONAL
    hass.services.async_register(DOMAIN, "popup", popup, vol.Schema({
        **TARGET_SCHEMA,
        vol.Optional("titel", default=""): cv.string,
        vol.Optional("text", default=""): cv.string,
        vol.Optional("kamera"): cv.string,
        vol.Optional("bild_url", default=""): cv.string,
        vol.Optional("knoepfe"): vol.Any(cv.string, [cv.string]),
        vol.Optional("dauer", default=60): vol.All(vol.Coerce(int), vol.Range(min=0, max=3600)),
        vol.Optional("bild_intervall"): vol.All(vol.Coerce(int), vol.Range(min=0, max=60)),
        vol.Optional("ton", default=False): cv.boolean,
        vol.Optional("id", default=""): cv.string,
    }), supports_response=opt)
    hass.services.async_register(DOMAIN, "popup_schliessen", popup_close, vol.Schema({**TARGET_SCHEMA, vol.Optional("id", default=""): cv.string}), supports_response=opt)
    hass.services.async_register(DOMAIN, "sms_senden", sms, vol.Schema({
        **TARGET_SCHEMA, vol.Optional("nummer", default=""): cv.string, vol.Required("text"): cv.string}), supports_response=opt)
    hass.services.async_register(DOMAIN, "sprachnachricht_aufnehmen", record, vol.Schema({
        **TARGET_SCHEMA, vol.Optional("sekunden", default=15): vol.All(vol.Coerce(int), vol.Range(min=2, max=60)),
        vol.Optional("ziel", default=""): cv.string}), supports_response=opt)
    hass.services.async_register(DOMAIN, "bildschirm", screen, vol.Schema({
        **TARGET_SCHEMA, vol.Required("an"): cv.boolean, vol.Optional("helligkeit", default=0): vol.All(vol.Coerce(int), vol.Range(min=0, max=100))}), supports_response=opt)
    hass.services.async_register(DOMAIN, "durchsage", announce, vol.Schema({
        **TARGET_SCHEMA, vol.Required("nachricht"): cv.string, vol.Optional("gong", default=True): cv.boolean}), supports_response=opt)


ACTIONS = ("popup", "popup_schliessen", "sms_senden", "sprachnachricht_aufnehmen", "bildschirm", "durchsage")
