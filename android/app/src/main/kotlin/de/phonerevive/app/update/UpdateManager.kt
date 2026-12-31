package de.phonerevive.app.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import de.phonerevive.app.BuildConfig
import de.phonerevive.app.Config
import de.phonerevive.app.platform.DeviceProbe
import de.phonerevive.app.platform.Http
import de.phonerevive.core.util.Json
import de.phonerevive.core.util.Log
import java.io.File

/**
 * Updates aus dem Heimnetz: Die Update-Quelle ist eine JSON-Datei, die HA ausliefert
 * (`/config/www/phone_revive/update.json` → `http://<ha>:8123/local/phone_revive/update.json`):
 * `{"version": "1.2.0", "apk": "phone-revive-1.2.0.apk", "notes": "…"}` (apk relativ oder absolut).
 * Das Format von GitHub Releases wird ebenfalls verstanden. Ohne Quelle wird nichts geprüft.
 * Installation als Device Owner still, sonst mit Bestätigungsdialog.
 */
class UpdateManager(private val ctx: Context, private val config: Config) {
    data class Release(val version: String, val apkUrl: String, val notes: String)

    @Volatile var latest: Release? = null
        private set

    fun check(): Release? {
        val url = config.updateUrl.trim()
        if (url.isEmpty()) return null
        return parse(url, Http.getString(url, mapOf("Accept" to "application/json")))?.also { latest = it }
    }

    companion object {
        /** Liest die Update-Beschreibung: eigenes Format oder GitHub Releases. */
        fun parse(sourceUrl: String, body: String): Release? {
            val json = Json.parseObject(body)
            (json["version"] as? String)?.let { v ->
                val apk = json["apk"] as? String ?: json["apk_url"] as? String ?: return null
                return Release(v.removePrefix("v"), resolve(sourceUrl, apk), (json["notes"] as? String ?: "").take(200))
            }
            val tag = (json["tag_name"] as? String)?.removePrefix("v") ?: return null
            @Suppress("UNCHECKED_CAST")
            val assets = json["assets"] as? List<Map<String, Any?>> ?: emptyList()
            val apk = assets.firstOrNull { (it["name"] as? String)?.endsWith(".apk") == true }?.get("browser_download_url") as? String ?: return null
            return Release(tag, apk, (json["body"] as? String ?: "").take(200))
        }

        fun resolve(base: String, ref: String): String = runCatching { java.net.URL(java.net.URL(base), ref).toString() }.getOrDefault(ref)

        fun compareVersions(a: String, b: String): Int {
            val pa = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
            val pb = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(pa.size, pb.size)) {
                val d = pa.getOrElse(i) { 0 } - pb.getOrElse(i) { 0 }
                if (d != 0) return d
            }
            return 0
        }
    }

    fun isNewer(r: Release): Boolean = compareVersions(r.version, BuildConfig.VERSION_NAME) > 0

    /** Lädt und installiert. Gibt eine Statusmeldung zurück. */
    fun install(r: Release): String {
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "phonerevive-${r.version}.apk")
        Http.download(r.apkUrl, file)
        Log.i("Update", "APK geladen: ${file.length()} Bytes")
        return if (Build.VERSION.SDK_INT >= 21 && DeviceProbe.isDeviceOwner(ctx)) installSilently(file) else installWithDialog(file)
    }

    private fun installSilently(file: File): String {
        if (Build.VERSION.SDK_INT < 21) return installWithDialog(file)
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        val id = pi.createSession(params)
        pi.openSession(id).use { session ->
            session.openWrite("app.apk", 0, file.length()).use { out -> file.inputStream().use { it.copyTo(out) }; session.fsync(out) }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val intent = PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallResultReceiver::class.java), flags)
            session.commit(intent.intentSender)
        }
        return "Update wird installiert, die App startet danach neu"
    }

    private fun installWithDialog(file: File): String {
        val uri: Uri = if (Build.VERSION.SDK_INT >= 24) ApkProvider.uriFor(file) else Uri.fromFile(file.also { it.setReadable(true, false); it.parentFile?.setExecutable(true, false) })
        @Suppress("DEPRECATION")
        val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).setData(uri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(intent)
        return "Installationsdialog geöffnet (Bestätigung am Gerät nötig)"
    }

}
