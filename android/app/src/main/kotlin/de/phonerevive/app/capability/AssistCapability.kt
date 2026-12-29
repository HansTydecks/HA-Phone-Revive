package de.phonerevive.app.capability

import de.phonerevive.app.kiosk.KioskBus
import de.phonerevive.app.platform.Microphone
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.esphome.EspHomeApiServer
import de.phonerevive.core.esphome.VoiceEvent
import de.phonerevive.core.esphome.VoiceSatelliteHandler
import de.phonerevive.core.util.Log

/**
 * Assist-Satellit über die ESPHome-API. Start per Mikrofon-Taste im Kiosk, per Taste in HA,
 * oder dauerhaft mit Wake-Word-Erkennung in HA (openWakeWord), dann streamt das Gerät ständig.
 * Antworten (TTS) kommen als URL und laufen über den Lautsprecher.
 */
class AssistCapability(sat: SatelliteContext, private val server: EspHomeApiServer) : AppCapability(sat), VoiceSatelliteHandler {
    @Volatile private var streaming = false
    @Volatile private var pipelineActive = false
    @Volatile private var continuous = sat.config.store.getBool("assist.continuous", false)
    @Volatile private var conversationId = ""
    @Volatile private var pendingTtsUrl: String? = null
    @Volatile private var lastStart = 0L

    private val mic = Microphone.Listener { pcm, len ->
        if (streaming) server.sendVoiceAudio(if (len == pcm.size) pcm.copyOf() else pcm.copyOf(len))
    }

    override fun start() {
        server.voiceAssistantEnabled = true
        server.voiceHandler = this
        KioskBus.assistEnabled = true
        KioskBus.startAssist = { startConversation() }
        registry.register(EntitySpec("assist_start", "Assist starten", EntityKind.BUTTON, icon = "mdi:microphone")) { c -> if (c is Command.Press) startConversation() }
        registry.register(EntitySpec("assist_continuous", "Wake-Word in HA (Dauer-Streaming)", EntityKind.SWITCH, icon = "mdi:account-voice", category = EntityCategory.CONFIG), continuous) { c ->
            if (c is Command.SetBool) {
                continuous = c.value; sat.config.store.putBool("assist.continuous", c.value); registry.update("assist_continuous", c.value)
                if (c.value) startWakeWordLoop() else { server.stopVoicePipeline(); stopStreaming() }
            }
        }
        registry.register(EntitySpec("assist_listening", "Hört zu", EntityKind.BINARY_SENSOR, icon = "mdi:ear-hearing"), false)
        registry.register(EntitySpec("assist_text", "Zuletzt verstanden", EntityKind.TEXT_SENSOR, icon = "mdi:text-recognition"), "")
        registry.register(EntitySpec("assist_response", "Letzte Antwort", EntityKind.TEXT_SENSOR, icon = "mdi:message-reply-text"), "")
        sat.main.postDelayed({ if (continuous) startWakeWordLoop() }, 10_000)
    }

    override fun stop() {
        stopStreaming()
        server.voiceHandler = null
        server.voiceAssistantEnabled = false
        KioskBus.assistEnabled = false
        KioskBus.startAssist = null
    }

    /** Gespräch sofort starten (ohne Wake-Word). */
    fun startConversation() {
        sat.media?.stopPlayback()
        if (pipelineActive) server.stopVoicePipeline()
        if (!server.startVoicePipeline(conversationId, useWakeWord = false)) {
            KioskBus.toast("Sprachassistent nicht verbunden. In HA: ESPHome-Gerät hinzufügen und Assist-Pipeline wählen.")
            return
        }
        pipelineActive = true
        lastStart = System.currentTimeMillis()
        setListening(true)
    }

    private fun startWakeWordLoop() {
        if (!continuous || pipelineActive) return
        if (!server.voiceReady) { sat.main.postDelayed({ startWakeWordLoop() }, 15_000); return }
        if (server.startVoicePipeline(conversationId, useWakeWord = true)) {
            pipelineActive = true
            lastStart = System.currentTimeMillis()
        }
    }

    override fun onPipelineStarted() {
        streaming = true
        Microphone.add(mic)
    }

    override fun onStopListening() {
        stopStreaming()
    }

    private fun stopStreaming() {
        streaming = false
        Microphone.remove(mic)
        setListening(false)
    }

    private fun setListening(on: Boolean) {
        registry.update("assist_listening", on)
        KioskBus.assistState(on)
    }

    override fun onEvent(type: Int, data: Map<String, String>) {
        when (type) {
            VoiceEvent.WAKE_WORD_END -> { setListening(true); sat.media?.stopPlayback(); KioskBus.requestScreen?.invoke(true) }
            VoiceEvent.STT_END -> data["text"]?.let { registry.update("assist_text", it) }
            VoiceEvent.INTENT_END -> data["conversation_id"]?.let { conversationId = it }
            VoiceEvent.TTS_START -> data["text"]?.let { registry.update("assist_response", it) }
            VoiceEvent.TTS_END -> pendingTtsUrl = data["url"]
            VoiceEvent.ERROR -> {
                Log.w("Assist", "Fehler: ${data["code"]} ${data["message"]}")
                pipelineActive = false
                stopStreaming()
                if (continuous) sat.main.postDelayed({ startWakeWordLoop() }, 3000)
            }
            VoiceEvent.RUN_END -> {
                pipelineActive = false
                stopStreaming()
                val url = pendingTtsUrl
                pendingTtsUrl = null
                val restart = { if (continuous) sat.main.postDelayed({ startWakeWordLoop() }, 500) }
                if (url != null && sat.media != null) sat.media!!.play(url, true) { restart() } else restart()
            }
        }
    }

    override fun onAnnounce(mediaUrl: String, text: String, preannounceUrl: String, startConversation: Boolean) {
        val media = sat.media
        val finish = {
            server.announceFinished(true)
            if (startConversation) sat.main.postDelayed({ startConversation() }, 300)
        }
        if (media == null) { finish(); return }
        KioskBus.requestScreen?.invoke(true)
        val main = {
            when {
                mediaUrl.isNotEmpty() -> media.play(mediaUrl, true) { finish() }
                text.isNotEmpty() -> media.speak(text) { finish() }
                else -> finish()
            }
        }
        if (preannounceUrl.isNotEmpty()) media.play(preannounceUrl, true) { main() } else main()
    }

    override fun tick() {
        // Hängende Pipeline nach 60 s zurücksetzen
        if (pipelineActive && !continuous && System.currentTimeMillis() - lastStart > 60_000) {
            server.stopVoicePipeline(); pipelineActive = false; stopStreaming()
        }
        if (continuous && !pipelineActive) startWakeWordLoop()
    }
}
