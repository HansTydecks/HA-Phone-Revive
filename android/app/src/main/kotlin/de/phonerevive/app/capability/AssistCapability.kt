package de.phonerevive.app.capability

import de.phonerevive.app.kiosk.KioskBus
import de.phonerevive.app.platform.Microphone
import de.phonerevive.app.platform.Sounds
import de.phonerevive.app.voice.WakeWordDetector
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.StateClass
import de.phonerevive.core.esphome.EspHomeApiServer
import de.phonerevive.core.esphome.TimerEvent
import de.phonerevive.core.esphome.VoiceEvent
import de.phonerevive.core.esphome.VoiceSatelliteHandler
import de.phonerevive.core.esphome.WakeWordConfig
import de.phonerevive.core.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * Assist-Satellit über die ESPHome-API.
 *
 * Start per Mikrofon-Taste im Kiosk, per Taste in HA oder per Wake-Word: entweder auf dem Gerät
 * erkannt ([WakeWordDetector], nur das Gespräch selbst geht an HA) oder in HA (openWakeWord,
 * das Gerät streamt dann dauerhaft). Antworten (TTS) kommen als URL und laufen über den
 * Lautsprecher; Musik wird währenddessen leiser. Fragt der Assistent zurück, hört das Gerät
 * danach von selbst wieder zu. Sprach-Timer aus HA laufen als Countdown auf dem Bildschirm
 * und klingeln am Ende, bis jemand sie stoppt.
 */
class AssistCapability(
    sat: SatelliteContext,
    private val server: EspHomeApiServer,
    private val detector: WakeWordDetector?,
) : AppCapability(sat), VoiceSatelliteHandler {
    companion object {
        const val MODE_OFF = "Aus"
        const val MODE_DEVICE = "Auf dem Gerät"
        const val MODE_HA = "In Home Assistant"
    }

    @Volatile private var streaming = false
    @Volatile private var pipelineActive = false
        set(v) { field = v; sat.soundEvents?.setPaused(v) }
    @Volatile private var wakeMode = initialMode()
    @Volatile private var conversationId = ""
    @Volatile private var pendingTtsUrl: String? = null
    @Volatile private var continueConversation = false
    @Volatile private var lastStart = 0L
    @Volatile private var beep = sat.config.store.getBool("assist.beep", true)
    private val timers = ConcurrentHashMap<String, KioskBus.Timer>()

    private val mic = Microphone.Listener { pcm, len ->
        if (streaming) server.sendVoiceAudio(if (len == pcm.size) pcm.copyOf() else pcm.copyOf(len))
    }

    private fun initialMode(): String {
        val s = sat.config.store
        val stored = s.getString("assist.wake_mode", "")
        if (stored.isNotEmpty()) return stored
        // Früher gab es nur den Schalter "Dauer-Streaming"
        return when {
            s.getBool("assist.continuous", false) -> MODE_HA
            detector != null -> MODE_DEVICE
            else -> MODE_OFF
        }
    }

    private fun modes() = listOfNotNull(MODE_OFF, if (detector != null) MODE_DEVICE else null, MODE_HA)

    override fun start() {
        server.voiceAssistantEnabled = true
        server.voiceHandler = this
        KioskBus.assistEnabled = true
        KioskBus.startAssist = { if (Sounds.alarmRunning) stopAlarm() else startConversation() }
        KioskBus.dismissAlarm = { stopAlarm() }
        if (wakeMode !in modes()) wakeMode = MODE_OFF
        Microphone.useEffects = sat.config.store.getBool("mic.effects", true)
        Microphone.gain = sat.config.store.getFloat("mic.gain", 1f)
        detector?.active = sat.config.store.getString("assist.wake_words", "").split(',').filter { it.isNotEmpty() }
            .ifEmpty { detector?.available?.take(1)?.map { it.id } ?: emptyList() }

        registry.register(EntitySpec("assist_start", "Assist starten", EntityKind.BUTTON, icon = "mdi:microphone")) { c -> if (c is Command.Press) startConversation() }
        registry.register(EntitySpec("assist_wake", "Wake-Word", EntityKind.SELECT, options = modes(), icon = "mdi:account-voice", category = EntityCategory.CONFIG), wakeMode) { c ->
            if (c is Command.SetText && c.value in modes()) setWakeMode(c.value)
        }
        registry.register(EntitySpec("assist_beep", "Signalton beim Zuhören", EntityKind.SWITCH, icon = "mdi:bell-ring-outline", category = EntityCategory.CONFIG), beep) { c ->
            if (c is Command.SetBool) { beep = c.value; sat.config.store.putBool("assist.beep", c.value); registry.update("assist_beep", c.value) }
        }
        registry.register(EntitySpec("mic_effects", "Mikrofon-Filter (Echo, Rauschen)", EntityKind.SWITCH, icon = "mdi:waveform", category = EntityCategory.CONFIG), Microphone.useEffects) { c ->
            if (c is Command.SetBool) { Microphone.useEffects = c.value; sat.config.store.putBool("mic.effects", c.value); registry.update("mic_effects", c.value); Microphone.restart() }
        }
        registry.register(EntitySpec("mic_gain", "Mikrofon-Verstärkung", EntityKind.NUMBER, min = 1f, max = 8f, step = 0.5f, unit = "×", icon = "mdi:microphone-plus", category = EntityCategory.CONFIG), Microphone.gain) { c ->
            if (c is Command.SetNumber) { Microphone.gain = c.value; sat.config.store.putFloat("mic.gain", c.value); registry.update("mic_gain", c.value) }
        }
        registry.register(EntitySpec("assist_listening", "Hört zu", EntityKind.BINARY_SENSOR, icon = "mdi:ear-hearing"), false)
        registry.register(EntitySpec("assist_text", "Zuletzt verstanden", EntityKind.TEXT_SENSOR, icon = "mdi:text-recognition"), "")
        registry.register(EntitySpec("assist_response", "Letzte Antwort", EntityKind.TEXT_SENSOR, icon = "mdi:message-reply-text"), "")
        registry.register(EntitySpec("timer_remaining", "Timer: Restzeit", EntityKind.SENSOR, unit = "s", deviceClass = "duration", stateClass = StateClass.MEASUREMENT, icon = "mdi:timer-sand"), 0f)
        registry.register(EntitySpec("timers", "Timer", EntityKind.TEXT_SENSOR, icon = "mdi:timer-outline"), "keine")
        registry.register(EntitySpec("timer_event", "Timer-Ereignis", EntityKind.EVENT, options = listOf("gestartet", "abgelaufen", "abgebrochen", "gestoppt"), icon = "mdi:timer-alert"))
        registry.register(EntitySpec("alarm_stop", "Timer-Klingeln stoppen", EntityKind.BUTTON, icon = "mdi:alarm-off")) { c -> if (c is Command.Press) stopAlarm() }
        sat.main.postDelayed({ applyWakeMode() }, 10_000)
    }

    override fun stop() {
        detector?.stop()
        stopStreaming()
        stopAlarm()
        sat.main.removeCallbacks(timerTick)
        server.voiceHandler = null
        server.voiceAssistantEnabled = false
        KioskBus.assistEnabled = false
        KioskBus.startAssist = null
        KioskBus.dismissAlarm = null
    }

    private fun setWakeMode(mode: String) {
        wakeMode = mode
        sat.config.store.putString("assist.wake_mode", mode)
        registry.update("assist_wake", mode)
        if (pipelineActive) { server.stopVoicePipeline(); pipelineActive = false; stopStreaming() }
        applyWakeMode()
    }

    private fun applyWakeMode() {
        if (wakeMode == MODE_DEVICE) {
            detector?.start { ww -> sat.main.post { onLocalWakeWord(ww.phrase) } }
        } else detector?.stop()
        if (wakeMode == MODE_HA) startWakeWordLoop()
    }

    private fun onLocalWakeWord(phrase: String) {
        // Wie bei ESPHome: das Wake-Word stoppt einen klingelnden Timer, statt ein Gespräch zu beginnen
        if (Sounds.alarmRunning) { stopAlarm(); return }
        if (pipelineActive) return
        Log.i("Assist", "Wake-Word erkannt: $phrase")
        startConversation(phrase)
    }

    /** Gespräch sofort starten (Taste, lokales Wake-Word oder Rückfrage des Assistenten). */
    fun startConversation(wakeWordPhrase: String = "") {
        sat.media?.stopAnnouncement()
        if (pipelineActive) server.stopVoicePipeline()
        if (!server.startVoicePipeline(conversationId, useWakeWord = false, wakeWordPhrase = wakeWordPhrase)) {
            KioskBus.toast("Sprachassistent nicht verbunden. In HA: ESPHome-Gerät hinzufügen und Assist-Pipeline wählen.")
            return
        }
        pipelineActive = true
        detector?.paused = true
        lastStart = System.currentTimeMillis()
        if (beep) Sounds.listening()
        sat.media?.duckFor("assist", true)
        KioskBus.requestScreen?.invoke(true)
        setListening(true)
    }

    private fun startWakeWordLoop() {
        if (wakeMode != MODE_HA || pipelineActive) return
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
        if (streaming && beep && wakeMode != MODE_HA) Sounds.done()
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
        if (on) KioskBus.conversation("listening")
    }

    private fun endRun() {
        pipelineActive = false
        stopStreaming()
        sat.media?.duckFor("assist", false)
        detector?.paused = false
    }

    override fun onEvent(type: Int, data: Map<String, String>) {
        when (type) {
            VoiceEvent.WAKE_WORD_END -> {
                if (Sounds.alarmRunning) { stopAlarm(); server.stopVoicePipeline(); return }
                setListening(true); sat.media?.stopAnnouncement(); sat.media?.duckFor("assist", true)
                if (beep) Sounds.listening()
                KioskBus.requestScreen?.invoke(true)
            }
            VoiceEvent.STT_END -> data["text"]?.let { registry.update("assist_text", it); KioskBus.conversation("user", it) }
            VoiceEvent.INTENT_END -> {
                data["conversation_id"]?.let { conversationId = it }
                continueConversation = data["continue_conversation"] == "1"
            }
            VoiceEvent.TTS_START -> data["text"]?.let { registry.update("assist_response", it); KioskBus.conversation("assistant", it) }
            VoiceEvent.TTS_END -> pendingTtsUrl = data["url"]
            VoiceEvent.ERROR -> {
                Log.w("Assist", "Fehler: ${data["code"]} ${data["message"]}")
                endRun()
                continueConversation = false
                KioskBus.conversation("end")
                if (wakeMode == MODE_HA) sat.main.postDelayed({ startWakeWordLoop() }, 3000)
            }
            VoiceEvent.RUN_END -> {
                endRun()
                val url = pendingTtsUrl
                pendingTtsUrl = null
                val again = continueConversation
                continueConversation = false
                val next = {
                    if (again) sat.main.postDelayed({ startConversation() }, 300)
                    else {
                        KioskBus.conversation("end")
                        if (wakeMode == MODE_HA) sat.main.postDelayed({ startWakeWordLoop() }, 500)
                    }
                }
                val media = sat.media
                if (url != null && media != null) media.play(url, true) { next() } else next()
            }
        }
    }

    override fun onAnnounce(mediaUrl: String, text: String, preannounceUrl: String, startConversation: Boolean) {
        val media = sat.media
        val finish = {
            server.announceFinished(true)
            if (startConversation) sat.main.postDelayed({ startConversation() }, 300)
        }
        if (text.isNotEmpty()) KioskBus.conversation("assistant", text)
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

    // ---------- Wake-Words für HA ----------

    override fun wakeWordConfig(): WakeWordConfig {
        val d = detector ?: return WakeWordConfig(emptyList(), emptyList(), 0)
        return WakeWordConfig(d.available, d.active, 1)
    }

    override fun onSetActiveWakeWords(ids: List<String>) {
        val d = detector ?: return
        val valid = ids.filter { id -> d.available.any { it.id == id } }
        d.active = valid
        sat.config.store.putString("assist.wake_words", valid.joinToString(","))
        Log.i("Assist", "Aktive Wake-Words: ${valid.ifEmpty { listOf("keine") }.joinToString()}")
    }

    // ---------- Timer ----------

    override fun onTimerEvent(event: TimerEvent) {
        val now = System.currentTimeMillis()
        when (event.type) {
            TimerEvent.STARTED, TimerEvent.UPDATED -> {
                timers[event.id] = KioskBus.Timer(event.id, event.name, event.totalSeconds, now + event.secondsLeft * 1000L,
                    event.active, event.secondsLeft)
                if (event.type == TimerEvent.STARTED) registry.fireEvent("timer_event", "gestartet")
            }
            TimerEvent.CANCELLED -> {
                timers.remove(event.id)
                registry.fireEvent("timer_event", "abgebrochen")
            }
            TimerEvent.FINISHED -> {
                val t = timers[event.id] ?: KioskBus.Timer(event.id, event.name, event.totalSeconds, now, true, 0)
                timers[event.id] = t.copy(ringing = true)
                registry.fireEvent("timer_event", "abgelaufen")
                KioskBus.requestScreen?.invoke(true)
                Sounds.startAlarm()
                sat.media?.duckFor("alarm", true)
            }
        }
        publishTimers()
        sat.main.removeCallbacks(timerTick)
        if (timers.isNotEmpty()) sat.main.post(timerTick)
    }

    private fun stopAlarm() {
        val ringing = timers.values.filter { it.ringing }
        if (ringing.isEmpty() && !Sounds.alarmRunning) return
        ringing.forEach { timers.remove(it.id) }
        Sounds.stopAlarm()
        sat.media?.duckFor("alarm", false)
        registry.fireEvent("timer_event", "gestoppt")
        publishTimers()
    }

    private fun publishTimers() {
        val list = timers.values.toList()
        KioskBus.publishTimers(list)
        val now = System.currentTimeMillis()
        val next = list.filter { !it.ringing }.minByOrNull { it.secondsLeft(now) }
        registry.update("timer_remaining", (next?.secondsLeft(now) ?: 0).toFloat())
        registry.update("timers", if (list.isEmpty()) "keine" else list.sortedBy { it.secondsLeft(now) }.joinToString(", ") {
            val label = it.name.ifEmpty { "Timer" }
            if (it.ringing) "$label: klingelt" else "$label: ${formatDuration(it.secondsLeft(now))}${if (!it.active) " (pausiert)" else ""}"
        })
    }

    /** Hält die Restzeit in HA aktuell (alle 5 s); die Anzeige im Kiosk zählt selbst jede Sekunde. */
    private val timerTick = object : Runnable {
        override fun run() {
            if (timers.isEmpty()) return
            // Klingelt ein Timer zu lange ohne Reaktion, stoppt der Ton von selbst (Sounds.startAlarm)
            if (!Sounds.alarmRunning && timers.values.any { it.ringing }) {
                timers.values.filter { it.ringing }.forEach { timers.remove(it.id) }
                sat.media?.duckFor("alarm", false)
            }
            publishTimers()
            sat.main.postDelayed(this, 5_000)
        }
    }

    override fun tick() {
        // Hängende Pipeline nach 60 s zurücksetzen
        if (pipelineActive && wakeMode != MODE_HA && System.currentTimeMillis() - lastStart > 60_000) {
            server.stopVoicePipeline(); endRun(); KioskBus.conversation("end")
        }
        if (wakeMode == MODE_HA && !pipelineActive) startWakeWordLoop()
    }
}

fun formatDuration(sec: Int): String {
    val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
    return if (h > 0) String.format(java.util.Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(java.util.Locale.ROOT, "%d:%02d", m, s)
}
