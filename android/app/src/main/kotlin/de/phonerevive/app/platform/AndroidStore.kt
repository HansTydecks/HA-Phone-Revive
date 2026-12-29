package de.phonerevive.app.platform

import android.content.Context
import de.phonerevive.core.util.KeyValueStore

class AndroidStore(context: Context) : KeyValueStore {
    private val prefs = context.getSharedPreferences("phonerevive", Context.MODE_PRIVATE)
    override fun getString(key: String, default: String): String = prefs.getString(key, default) ?: default
    override fun putString(key: String, value: String) { prefs.edit().putString(key, value).apply() }

    /** Sofort auf die Platte schreiben (z. B. kurz vor einem Absturz, wenn der Prozess gleich endet). */
    fun putStringNow(key: String, value: String) { prefs.edit().putString(key, value).commit() }
}
