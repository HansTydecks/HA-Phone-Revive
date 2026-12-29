"""Legacy-STT-Plattform: zählt die Audio-Bytes und erkennt immer denselben Satz."""
from collections.abc import AsyncIterable

from homeassistant.components.stt import (
    AudioBitRates, AudioChannels, AudioCodecs, AudioFormats, AudioSampleRates,
    Provider, SpeechMetadata, SpeechResult, SpeechResultState,
)

SENTENCE = "Schalte Testlicht ein"
RECEIVED = {"bytes": 0}


async def async_get_engine(hass, config, discovery_info=None):
    return FakeProvider()


class FakeProvider(Provider):
    name = "fakestt"

    @property
    def supported_languages(self): return ["de", "de-DE"]
    @property
    def supported_formats(self): return [AudioFormats.WAV]
    @property
    def supported_codecs(self): return [AudioCodecs.PCM]
    @property
    def supported_bit_rates(self): return [AudioBitRates.BITRATE_16]
    @property
    def supported_sample_rates(self): return [AudioSampleRates.SAMPLERATE_16000]
    @property
    def supported_channels(self): return [AudioChannels.CHANNEL_MONO]

    async def async_process_audio_stream(self, metadata: SpeechMetadata, stream: AsyncIterable[bytes]) -> SpeechResult:
        async for chunk in stream:
            RECEIVED["bytes"] += len(chunk)
        self.hass.data["fakestt_bytes"] = RECEIVED["bytes"]
        return SpeechResult(SENTENCE, SpeechResultState.SUCCESS)
