package de.phonerevive.core.util

import java.util.concurrent.ConcurrentHashMap

/** Einfache Einstellungs-Ablage. Android nutzt SharedPreferences, Tests eine Map. */
interface KeyValueStore {
    fun getString(key: String, default: String): String
    fun putString(key: String, value: String)

    fun getInt(key: String, default: Int) = getString(key, default.toString()).toIntOrNull() ?: default
    fun putInt(key: String, value: Int) = putString(key, value.toString())
    fun getFloat(key: String, default: Float) = getString(key, default.toString()).toFloatOrNull() ?: default
    fun putFloat(key: String, value: Float) = putString(key, value.toString())
    fun getBool(key: String, default: Boolean) = getString(key, default.toString()).toBooleanStrictOrNullCompat() ?: default
    fun putBool(key: String, value: Boolean) = putString(key, value.toString())
}

private fun String.toBooleanStrictOrNullCompat(): Boolean? = when (this) { "true" -> true; "false" -> false; else -> null }

class MemoryStore : KeyValueStore {
    private val map = ConcurrentHashMap<String, String>()
    override fun getString(key: String, default: String) = map[key] ?: default
    override fun putString(key: String, value: String) { map[key] = value }
}
