package de.phonerevive.core.entity

/** Art einer Entity. Die Adapter (ESPHome, MQTT) übersetzen sie in ihre eigenen Typen. */
enum class EntityKind { SENSOR, BINARY_SENSOR, TEXT_SENSOR, SWITCH, NUMBER, SELECT, TEXT, BUTTON, LIGHT, CAMERA, MEDIA_PLAYER, EVENT }

enum class EntityCategory(val esphome: Int, val mqtt: String?) { NONE(0, null), CONFIG(1, "config"), DIAGNOSTIC(2, "diagnostic") }

enum class StateClass(val esphome: Int, val mqtt: String?) { NONE(0, null), MEASUREMENT(1, "measurement"), TOTAL_INCREASING(2, "total_increasing"), TOTAL(3, "total") }

/** Zustand eines Lichts (Bildschirm, Taschenlampe). Helligkeit 0..1. */
data class LightState(val on: Boolean, val brightness: Float = 1f)

// ANNOUNCING wird als PLAYING (2) gemeldet: HA (getestet bis 2026.2) kennt den Wert 4 nicht und wirft KeyError
enum class MediaState(val esphome: Int) { IDLE(1), PLAYING(2), PAUSED(3), ANNOUNCING(2) }

data class MediaPlayerState(val state: MediaState, val volume: Float, val muted: Boolean)

/** Ein Befehl aus Home Assistant an eine Entity. */
sealed class Command {
    data class SetBool(val value: Boolean) : Command()
    data class SetNumber(val value: Float) : Command()
    data class SetText(val value: String) : Command()
    object Press : Command()
    data class SetLight(val on: Boolean?, val brightness: Float?) : Command()
    data class Media(val action: MediaAction, val url: String? = null, val volume: Float? = null, val announcement: Boolean = false) : Command()
}

enum class MediaAction { PLAY, PAUSE, STOP, MUTE, UNMUTE, VOLUME, PLAY_URL, TURN_ON, TURN_OFF }

/** Beschreibung einer Entity. Unveränderlich; der Zustand lebt im [EntityRegistry]. */
data class EntitySpec(
    val objectId: String,
    val name: String,
    val kind: EntityKind,
    val icon: String = "",
    val category: EntityCategory = EntityCategory.NONE,
    val deviceClass: String = "",
    val unit: String = "",
    val accuracy: Int = 0,
    val stateClass: StateClass = StateClass.NONE,
    val min: Float = 0f,
    val max: Float = 100f,
    val step: Float = 1f,
    /** Für SELECT die Optionen, für EVENT die Event-Typen. */
    val options: List<String> = emptyList(),
    val textMaxLength: Int = 255,
    /** Für TEXT: Eingabe verdeckt anzeigen (Schlüssel, Passwörter). */
    val password: Boolean = false,
    /** Für LIGHT: ob Helligkeit unterstützt wird. */
    val dimmable: Boolean = true,
    val disabledByDefault: Boolean = false,
) {
    /** ESPHome-Schlüssel: FNV-1-Hash der object_id, wie in ESPHome selbst. */
    val key: Int = fnv1Hash(objectId)

    companion object {
        fun fnv1Hash(s: String): Int {
            var hash = 2166136261L.toInt()
            for (b in s.toByteArray(Charsets.UTF_8)) {
                hash *= 16777619
                hash = hash xor (b.toInt() and 0xFF)
            }
            return hash
        }
    }
}

/** Argument einer benutzerdefinierten Aktion (ESPHome "user service"). */
data class ActionArg(val name: String, val type: ArgType)

enum class ArgType(val esphome: Int) { BOOL(0), INT(1), FLOAT(2), STRING(3) }

class DeviceAction(val name: String, val args: List<ActionArg>, val handler: (Map<String, Any>) -> Unit) {
    val key: Int = EntitySpec.fnv1Hash("action_$name")
}
