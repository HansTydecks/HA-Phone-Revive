"""Updates im Heimnetz: HA liefert die APK selbst aus, die Geräte brauchen kein Internet."""

from __future__ import annotations

import json
import os
import re
import shutil
import zipfile

from homeassistant.core import HomeAssistant
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.network import NoURLAvailableError, get_url

from .const import WWW_DIR

_VERSION_RE = re.compile(r"(\d+\.\d+(?:\.\d+)?(?:[-.][0-9A-Za-z]+)?)")


def _guess_version(name: str) -> str | None:
    m = _VERSION_RE.search(os.path.splitext(os.path.basename(name))[0])
    return m.group(1) if m else None


def _copy_and_describe(src: str, dest_dir: str, version: str) -> str:
    if not os.path.isfile(src):
        raise HomeAssistantError(f"APK nicht gefunden: {src}")
    if not zipfile.is_zipfile(src):
        raise HomeAssistantError(f"Keine gültige APK: {src}")
    os.makedirs(dest_dir, exist_ok=True)
    apk_name = f"phone-revive-{version}.apk"
    dest = os.path.join(dest_dir, apk_name)
    if os.path.abspath(src) != os.path.abspath(dest):
        shutil.copyfile(src, dest)
    # Alte APKs aufräumen, nur die aktuelle bleibt liegen
    for f in os.listdir(dest_dir):
        if f.endswith(".apk") and f != apk_name:
            os.remove(os.path.join(dest_dir, f))
    with open(os.path.join(dest_dir, "update.json"), "w", encoding="utf-8") as fh:
        json.dump({"version": version, "apk": apk_name}, fh)
    return apk_name


async def publish_update(hass: HomeAssistant, apk: str, version: str | None, base_url: str | None) -> str:
    """Kopiert die APK nach /config/www/phone_revive und gibt die URL der update.json zurück."""
    src = os.path.realpath(apk if os.path.isabs(apk) else hass.config.path(apk))
    config_dir = os.path.realpath(hass.config.path())
    if not hass.config.is_allowed_path(src) and not src.startswith(config_dir + os.sep):
        raise HomeAssistantError(f"Pfad nicht erlaubt: {src}")
    ver = version or _guess_version(src)
    if not ver:
        raise HomeAssistantError("Version nicht erkennbar, bitte 'version' angeben")
    dest_dir = hass.config.path("www", WWW_DIR)
    await hass.async_add_executor_job(_copy_and_describe, src, dest_dir, ver)
    if not base_url:
        try:
            base_url = get_url(hass, allow_external=False, allow_cloud=False, prefer_external=False)
        except NoURLAvailableError as err:
            raise HomeAssistantError("Keine interne HA-Adresse bekannt, bitte 'base_url' angeben") from err
    return f"{base_url.rstrip('/')}/local/{WWW_DIR}/update.json"
