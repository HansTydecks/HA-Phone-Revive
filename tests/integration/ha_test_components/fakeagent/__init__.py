"""Gesprächsagent für Tests: stellt auf „Frag mich was“ eine Rückfrage (Antwort endet mit „?“).

Wie ein LLM-Agent: HA setzt dann continue_conversation, und der Satellit soll von selbst
wieder zuhören.
"""
from homeassistant.const import Platform

PLATFORMS = [Platform.CONVERSATION]


async def async_setup_entry(hass, entry):
    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    return True


async def async_unload_entry(hass, entry):
    return await hass.config_entries.async_unload_platforms(entry, PLATFORMS)
