package de.phonerevive.app.capability

import android.annotation.TargetApi
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.entity.LightState
import de.phonerevive.core.util.Log

/** Taschenlampe als Licht (z. B. als Nachtlicht oder Alarm-Blitz). */
class FlashlightCapability(sat: SatelliteContext) : AppCapability(sat) {
    @Suppress("DEPRECATION")
    private var legacyCamera: android.hardware.Camera? = null

    override fun start() {
        registry.register(EntitySpec("flashlight", "Taschenlampe", EntityKind.LIGHT, icon = "mdi:flashlight", dimmable = false), LightState(false)) { c ->
            if (c is Command.SetLight) set(c.on ?: true)
        }
    }

    override fun stop() { set(false) }

    private fun set(on: Boolean) {
        val ok = when {
            sat.camera?.active == true -> sat.camera!!.setTorch(on)
            Build.VERSION.SDK_INT >= 23 -> torch23(on)
            else -> torchLegacy(on)
        }
        if (ok) registry.update("flashlight", LightState(on))
    }

    @TargetApi(23)
    private fun torch23(on: Boolean): Boolean = try {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.first { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
        cm.setTorchMode(id, on); true
    } catch (e: Exception) { Log.w("Flash", "$e"); false }

    @Suppress("DEPRECATION")
    private fun torchLegacy(on: Boolean): Boolean = try {
        if (on) {
            val cam = legacyCamera ?: android.hardware.Camera.open().also { legacyCamera = it }
            val p = cam.parameters
            p.flashMode = android.hardware.Camera.Parameters.FLASH_MODE_TORCH
            cam.parameters = p
            cam.setPreviewTexture(android.graphics.SurfaceTexture(7))
            cam.startPreview()
        } else {
            legacyCamera?.let { it.stopPreview(); it.release() }
            legacyCamera = null
        }
        true
    } catch (e: Exception) { Log.w("Flash", "$e"); false }
}
