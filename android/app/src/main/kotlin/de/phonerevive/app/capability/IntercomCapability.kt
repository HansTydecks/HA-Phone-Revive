package de.phonerevive.app.capability

import de.phonerevive.app.kiosk.KioskBus
import de.phonerevive.app.platform.FileServer
import de.phonerevive.app.platform.Microphone
import de.phonerevive.app.platform.Sounds
import de.phonerevive.core.entity.ActionArg
import de.phonerevive.core.entity.ArgType
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.DeviceAction
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * Gegensprechen von Raum zu Raum: Das Gerät nimmt eine Sprachnachricht auf (Knopf in HA, Aktion
 * oder Geste) und meldet sie per HA-Ereignis mit einer Adresse im Heimnetz. Der Blueprint
 * „Sprachnachricht weiterleiten“ spielt sie auf einem anderen Gerät oder Lautsprecher ab.
 * Abspielen kann jedes Phone-Revive-Gerät über seinen Media-Player.
 */
class IntercomCapability(sat: SatelliteContext) : AppCapability(sat) {
    @Volatile private var recording = false
    private var target = ""

    override fun start() {
        registry.register(EntitySpec("intercom_record", "Sprachnachricht aufnehmen", EntityKind.BUTTON, icon = "mdi:microphone-message")) { c ->
            if (c is Command.Press) record(15, "")
        }
        registry.register(EntitySpec("intercom_recording", "Nimmt Sprachnachricht auf", EntityKind.BINARY_SENSOR, icon = "mdi:record-rec"), false)
        registry.register(EntitySpec("intercom_last", "Letzte Sprachnachricht", EntityKind.TEXT_SENSOR, icon = "mdi:play-circle"), "")
        registry.registerAction(DeviceAction("sprachnachricht", listOf(ActionArg("sekunden", ArgType.INT), ActionArg("ziel", ArgType.STRING))) { a ->
            sat.main.post { record(((a["sekunden"] as? Int) ?: 15).coerceIn(2, 60), (a["ziel"] as? String).orEmpty()) }
        })
        FileServer.ensureStarted()
    }

    /** Nimmt bis zu [maxSec] auf; endet früher nach 2 s Stille (sobald gesprochen wurde). */
    fun record(maxSec: Int, to: String) {
        if (recording) return
        recording = true
        target = to
        registry.update("intercom_recording", true)
        KioskBus.conversation("listening", "Sprachnachricht …")
        Sounds.listening()
        val buf = ByteArrayOutputStream()
        val start = System.currentTimeMillis()
        var spoke = false
        var lastLoud = start
        val l = object : Microphone.Listener {
            override fun onAudio(pcm: ByteArray, len: Int) {
                if (!recording) return
                buf.write(pcm, 0, len)
                val now = System.currentTimeMillis()
                if (Microphone.dbfs(pcm, len) > -45) { spoke = true; lastLoud = now }
                if (now - start > maxSec * 1000L || (spoke && now - lastLoud > 2000) || (!spoke && now - start > 6000)) {
                    recording = false
                    Microphone.remove(this)
                    sat.main.post { finish(buf.toByteArray(), spoke) }
                }
            }
        }
        Microphone.add(l)
    }

    private fun finish(pcm: ByteArray, spoke: Boolean) {
        registry.update("intercom_recording", false)
        Sounds.done()
        KioskBus.conversation("clear")
        if (!spoke) { Log.i("Intercom", "Nichts gesagt, keine Nachricht"); return }
        val dir = File(ctx.cacheDir, "voice").apply { mkdirs() }
        dir.listFiles()?.sortedBy { it.lastModified() }?.dropLast(9)?.forEach { it.delete() }
        val f = File(dir, "msg_${System.currentTimeMillis()}.wav")
        writeWav(f, pcm)
        val path = FileServer.publish(f, "audio/wav")
        val url = "http://${de.phonerevive.app.platform.NetUtil.ipAddress(ctx)}:${FileServer.PORT}$path"
        val secs = pcm.size / (Microphone.SAMPLE_RATE * 2)
        registry.update("intercom_last", url, force = true)
        sat.haEvent("voice_message", mapOf("url" to url, "seconds" to secs.toString(), "target" to target))
        Log.i("Intercom", "Sprachnachricht ($secs s) bereit")
    }

    private fun writeWav(f: File, pcm: ByteArray) {
        RandomAccessFile(f, "rw").use { r ->
            r.setLength(0)
            fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
            fun le16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
            r.write("RIFF".toByteArray()); r.write(le32(36 + pcm.size)); r.write("WAVEfmt ".toByteArray())
            r.write(le32(16)); r.write(le16(1)); r.write(le16(1)); r.write(le32(Microphone.SAMPLE_RATE))
            r.write(le32(Microphone.SAMPLE_RATE * 2)); r.write(le16(2)); r.write(le16(16))
            r.write("data".toByteArray()); r.write(le32(pcm.size)); r.write(pcm)
        }
    }
}
