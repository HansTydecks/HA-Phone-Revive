"""Test-Lautsprecher: speichert die zuletzt abgespielte Adresse als Attribut."""
from homeassistant.components.media_player import MediaPlayerEntity, MediaPlayerEntityFeature, MediaPlayerState


async def async_setup_platform(hass, config, async_add_entities, discovery_info=None):
    async_add_entities([FakePlayer(config.get("name", "Testlautsprecher"))])


class FakePlayer(MediaPlayerEntity):
    _attr_supported_features = MediaPlayerEntityFeature.PLAY_MEDIA | MediaPlayerEntityFeature.MEDIA_ANNOUNCE
    _attr_state = MediaPlayerState.IDLE

    def __init__(self, name):
        self._attr_name = name
        self._attr_unique_id = "fakeplayer_" + name.lower()

    async def async_play_media(self, media_type, media_id, **kwargs):
        self._attr_media_content_id = media_id
        self._attr_state = MediaPlayerState.PLAYING
        self.async_write_ha_state()
