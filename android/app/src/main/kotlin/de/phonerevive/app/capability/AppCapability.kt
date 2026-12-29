package de.phonerevive.app.capability

import android.content.Context
import android.os.Handler
import android.os.Looper
import de.phonerevive.app.Config
import de.phonerevive.core.entity.EntityRegistry
import de.phonerevive.core.entity.HomeAssistantBridge
import de.phonerevive.core.esphome.EspHomeApiServer

/** Alles, was eine Fähigkeit vom laufenden Satelliten braucht. */
class SatelliteContext(
    val app: Context,
    val config: Config,
    val registry: EntityRegistry,
    val bridge: HomeAssistantBridge,
    val espHome: EspHomeApiServer?,
) {
    val main = Handler(Looper.getMainLooper())
    var media: MediaCapability? = null
    var camera: CameraCapability? = null
    var soundLevel: SoundLevelCapability? = null
}

/** Eine Fähigkeit des Geräts (Kamera, Sensoren, ...). Registriert ihre Entities in [start]. */
abstract class AppCapability(protected val sat: SatelliteContext) {
    protected val ctx: Context get() = sat.app
    protected val registry: EntityRegistry get() = sat.registry
    abstract fun start()
    open fun stop() {}
    /** Wird alle 30 s vom Dienst aufgerufen. */
    open fun tick() {}
}
