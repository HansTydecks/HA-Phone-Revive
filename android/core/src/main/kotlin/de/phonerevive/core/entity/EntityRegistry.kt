package de.phonerevive.core.entity

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Zentrale Ablage aller Entities eines Geräts.
 * Fähigkeiten melden Zustände, Transporte (ESPHome, MQTT) lesen sie und leiten Befehle zurück.
 */
class EntityRegistry {
    fun interface Listener {
        fun onStateChanged(spec: EntitySpec, state: Any?)
    }

    fun interface StructureListener {
        fun onStructureChanged()
    }

    private val specs = LinkedHashMap<String, EntitySpec>()
    private val states = ConcurrentHashMap<String, Any>()
    private val handlers = ConcurrentHashMap<String, (Command) -> Unit>()
    private val actions = LinkedHashMap<String, DeviceAction>()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val structureListeners = CopyOnWriteArrayList<StructureListener>()

    @Synchronized
    fun register(spec: EntitySpec, initial: Any? = null, handler: ((Command) -> Unit)? = null): EntitySpec {
        specs[spec.objectId] = spec
        if (initial != null) states[spec.objectId] = initial
        if (handler != null) handlers[spec.objectId] = handler
        structureListeners.forEach { it.onStructureChanged() }
        return spec
    }

    @Synchronized
    fun unregister(objectId: String) {
        specs.remove(objectId)
        states.remove(objectId)
        handlers.remove(objectId)
        structureListeners.forEach { it.onStructureChanged() }
    }

    @Synchronized
    fun registerAction(action: DeviceAction) {
        actions[action.name] = action
        structureListeners.forEach { it.onStructureChanged() }
    }

    @Synchronized
    fun all(): List<EntitySpec> = specs.values.toList()

    @Synchronized
    fun actions(): List<DeviceAction> = actions.values.toList()

    @Synchronized
    fun byKey(key: Int): EntitySpec? = specs.values.firstOrNull { it.key == key }

    @Synchronized
    fun byObjectId(id: String): EntitySpec? = specs[id]

    fun actionByKey(key: Int): DeviceAction? = synchronized(this) { actions.values.firstOrNull { it.key == key } }

    fun state(objectId: String): Any? = states[objectId]

    /** Setzt einen Zustand. Listener werden nur bei echter Änderung benachrichtigt (außer [force]). */
    fun update(objectId: String, state: Any?, force: Boolean = false) {
        val spec = synchronized(this) { specs[objectId] } ?: return
        val old = states[objectId]
        if (!force && old == state) return
        if (state == null) states.remove(objectId) else states[objectId] = state
        listeners.forEach { runCatching { it.onStateChanged(spec, state) } }
    }

    /** Löst ein Event aus (EVENT-Entities haben keinen dauerhaften Zustand). */
    fun fireEvent(objectId: String, eventType: String) = update(objectId, eventType, force = true)

    fun dispatch(objectId: String, command: Command) {
        val handler = handlers[objectId] ?: return
        handler(command)
    }

    fun addListener(l: Listener) = listeners.add(l)
    fun removeListener(l: Listener) = listeners.remove(l)
    fun addStructureListener(l: StructureListener) = structureListeners.add(l)
    fun removeStructureListener(l: StructureListener) = structureListeners.remove(l)
}
