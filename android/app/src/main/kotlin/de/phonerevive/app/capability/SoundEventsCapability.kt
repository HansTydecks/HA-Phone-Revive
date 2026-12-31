package de.phonerevive.app.capability

import de.phonerevive.app.platform.Microphone
import de.phonerevive.app.sound.YamnetClassifier
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.sound.AlarmToneDetector
import de.phonerevive.core.sound.SoundEventFilter
import de.phonerevive.core.sound.SoundType
import de.phonerevive.core.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Geräusch-Erkennung, vollständig auf dem Gerät (kein Audio verlässt das Gerät):
 *  - Rauch- und CO-Melder am genormten Piepton-Takt (reine Signalverarbeitung, sehr sparsam),
 *  - optional KI (YAMNet) für Glasbruch, Baby, Hund, Klingel, Klopfen, Schrei, Sirene …
 * Meldet ein Ereignis-Entity und binäre Sensoren; HA-Automationen reagieren darauf.
 */
class SoundEventsCapability(sat: SatelliteContext) : AppCapability(sat) {
    private val store = sat.config.store
    private val tone = AlarmToneDetector()
    private val filter = SoundEventFilter()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "sound-ai").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val busy = AtomicBoolean(false)
    @Volatile private var yamnet: YamnetClassifier? = null
    @Volatile private var aiEnabled = store.getBool("sound.ai", Runtime.getRuntime().availableProcessors() >= 4)
    @Volatile private var paused = false
    private val ring = FloatArray(YamnetClassifier.WINDOW)
    private var ringPos = 0
    private var ringFilled = 0
    private var sinceLast = 0
    private var smokeState = false
    private var coState = false
    private val activeState = HashMap<SoundType, Boolean>()

    private val listener = Microphone.Listener { pcm, len ->
        // Rauchmelder-Töne immer prüfen (Sicherheit); die KI-Erkennung nicht, solange das Gerät selbst
        // spricht, zuhört oder Musik spielt, sonst „hört“ sie den eigenen Lautsprecher
        val alarms = tone.feed(pcm, len)
        for (a in alarms) sat.main.post { onToneAlarm(a) }
        if (aiEnabled && !paused && sat.media?.isPlaying != true) collect(pcm, len)
    }

    private val stateTick = object : Runnable {
        override fun run() {
            val smoke = tone.smokeActive(); val co = tone.coActive()
            if (smoke != smokeState) { smokeState = smoke; registry.update("smoke_alarm_heard", smoke) }
            if (co != coState) { coState = co; registry.update("co_alarm_heard", co) }
            val now = System.currentTimeMillis()
            for (t in listOf(SoundType.GLASS, SoundType.BABY, SoundType.DOG)) {
                val on = filter.active(t, now)
                if (activeState[t] != on) { activeState[t] = on; registry.update("sound_${t.id}", on) }
            }
            sat.main.postDelayed(this, 1000)
        }
    }

    override fun start() {
        filter.enabled = store.getString("sound.types", "").split(',').mapNotNull { SoundType.byId(it) }.toSet().ifEmpty { SoundType.defaults }
        filter.sensitivityFactor = store.getFloat("sound.sensitivity", 1f)
        val types = SoundType.values().map { it.id } + listOf("co_melder")
        registry.register(EntitySpec("sound_event", "Geräusch erkannt", EntityKind.EVENT, options = types, icon = "mdi:ear-hearing"))
        registry.register(EntitySpec("sound_last", "Zuletzt gehört", EntityKind.TEXT_SENSOR, icon = "mdi:waveform"), "–")
        registry.register(EntitySpec("smoke_alarm_heard", "Rauchmelder-Alarm hörbar", EntityKind.BINARY_SENSOR, deviceClass = "smoke"), false)
        registry.register(EntitySpec("co_alarm_heard", "CO-Melder-Alarm hörbar", EntityKind.BINARY_SENSOR, deviceClass = "carbon_monoxide"), false)
        registry.register(EntitySpec("sound_glasbruch", "Glasbruch", EntityKind.BINARY_SENSOR, deviceClass = "safety"), false)
        registry.register(EntitySpec("sound_baby", "Baby weint", EntityKind.BINARY_SENSOR, deviceClass = "sound"), false)
        registry.register(EntitySpec("sound_hund", "Hund bellt", EntityKind.BINARY_SENSOR, deviceClass = "sound"), false)
        registry.register(EntitySpec("sound_ai", "KI-Geräuscherkennung", EntityKind.SWITCH, category = EntityCategory.CONFIG, icon = "mdi:brain"), aiEnabled) { c ->
            if (c is Command.SetBool) { setAi(c.value) }
        }
        registry.register(EntitySpec("sound_sensitivity", "Geräusch-Empfindlichkeit", EntityKind.NUMBER, min = 0.5f, max = 1.5f, step = 0.05f,
            category = EntityCategory.CONFIG, icon = "mdi:tune"), 2f - filter.sensitivityFactor) { c ->
            if (c is Command.SetNumber) {
                // Höherer Wert = empfindlicher = niedrigere Schwellen
                filter.sensitivityFactor = (2f - c.value).coerceIn(0.5f, 1.5f)
                store.putFloat("sound.sensitivity", filter.sensitivityFactor)
                registry.update("sound_sensitivity", c.value)
            }
        }
        if (aiEnabled) loadModel()
        Microphone.add(listener)
        sat.main.postDelayed(stateTick, 1000)
        sat.soundEvents = this
    }

    override fun stop() {
        Microphone.remove(listener)
        sat.main.removeCallbacks(stateTick)
        worker.execute { yamnet?.close(); yamnet = null }
        sat.soundEvents = null
    }

    /** Während eines Sprachdialogs nicht klassifizieren (spart Rechenzeit, keine Fehlalarme durch TTS). */
    fun setPaused(p: Boolean) { paused = p }

    private fun setAi(on: Boolean) {
        aiEnabled = on
        store.putBool("sound.ai", on)
        registry.update("sound_ai", on)
        if (on) loadModel() else worker.execute { yamnet?.close(); yamnet = null }
    }

    private fun loadModel() {
        worker.execute {
            if (yamnet != null) return@execute
            yamnet = runCatching { YamnetClassifier(sat.app) }.onFailure {
                Log.w("Sound", "YAMNet nicht ladbar: $it")
                sat.main.post { aiEnabled = false; registry.update("sound_ai", false) }
            }.getOrNull()
        }
    }

    /** Sammelt Audio; alle 0,5 s wird das letzte Fenster im Hintergrund klassifiziert. */
    private fun collect(pcm: ByteArray, len: Int) {
        var i = 0
        while (i + 1 < len) {
            ring[ringPos] = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort() / 32768f
            ringPos = (ringPos + 1) % ring.size
            if (ringFilled < ring.size) ringFilled++
            sinceLast++
            i += 2
        }
        if (ringFilled < ring.size || sinceLast < Microphone.SAMPLE_RATE / 2) return
        sinceLast = 0
        val model = yamnet ?: return
        if (!busy.compareAndSet(false, true)) return // altes Gerät noch beschäftigt: Fenster auslassen
        val window = FloatArray(ring.size)
        val tail = ring.size - ringPos
        System.arraycopy(ring, ringPos, window, 0, tail)
        System.arraycopy(ring, 0, window, tail, ringPos)
        worker.execute {
            try {
                val scores = model.classify(window)
                val now = System.currentTimeMillis()
                val hits = filter.onScores(scores, now)
                val best = filter.best(scores, model.labels)
                sat.main.post {
                    if (best != null && best.second > 0.3f && best.first != "Silence") registry.update("sound_last", "${best.first} (${(best.second * 100).toInt()} %)")
                    for (h in hits) fire(h.type.id, h.type.label, h.score)
                }
            } catch (e: Exception) {
                Log.w("Sound", "Klassifizierung fehlgeschlagen: $e")
            } finally { busy.set(false) }
        }
    }

    private fun onToneAlarm(kind: AlarmToneDetector.Kind) {
        when (kind) {
            AlarmToneDetector.Kind.SMOKE -> { fire(SoundType.SMOKE_ALARM.id, "Rauchmelder", 1f); smokeState = true; registry.update("smoke_alarm_heard", true) }
            AlarmToneDetector.Kind.CO -> { fire("co_melder", "CO-Melder", 1f); coState = true; registry.update("co_alarm_heard", true) }
        }
    }

    private val lastFired = HashMap<String, Long>()

    private fun fire(type: String, label: String, score: Float) {
        val now = System.currentTimeMillis()
        // Rauchmelder kommt oft doppelt (Takt-Erkennung und KI); ein Melder-Alarm ist auch kein „Wecker“
        if (now - (lastFired[type] ?: 0L) < 15_000) return
        if (type == SoundType.ALARM.id && (tone.smokeActive() || tone.coActive() || now - (lastFired[SoundType.SMOKE_ALARM.id] ?: 0L) < 15_000)) return
        lastFired[type] = now
        Log.i("Sound", "Geräusch: $label (${(score * 100).toInt()} %)")
        registry.fireEvent("sound_event", type)
        sat.haEvent("sound", mapOf("type" to type, "label" to label, "score" to (Math.round(score * 100) / 100.0).toString()))
        if (type == SoundType.SMOKE_ALARM.id || type == SoundType.GLASS.id || type == "co_melder") sat.wakeScreen("sound:$type")
    }
}
