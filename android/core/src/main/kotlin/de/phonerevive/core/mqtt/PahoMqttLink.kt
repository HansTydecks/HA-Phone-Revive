package de.phonerevive.core.mqtt

import de.phonerevive.core.util.Log
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.util.concurrent.ConcurrentHashMap

/** MQTT-Verbindung über Eclipse Paho (läuft auch auf Android 4.4). Verbindet selbstständig neu. */
class PahoMqttLink(
    private val serverUri: String,
    clientId: String,
    private val username: String?,
    private val password: String?,
) : MqttLink {
    private val client = MqttClient(serverUri, "phonerevive-$clientId", MemoryPersistence())
    private val handlers = ConcurrentHashMap<String, (String, ByteArray) -> Unit>()
    @Volatile private var onConnected: (() -> Unit)? = null
    @Volatile private var stopped = false
    private val dispatcher = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "mqtt-dispatch").apply { isDaemon = true } }

    override val isConnected: Boolean get() = client.isConnected

    override fun connect(willTopic: String, willPayload: String, onConnected: () -> Unit) {
        this.onConnected = onConnected
        val opts = MqttConnectOptions().apply {
            isAutomaticReconnect = true
            isCleanSession = true
            keepAliveInterval = 30
            connectionTimeout = 15
            maxInflight = 100
            setWill(willTopic, willPayload.toByteArray(), 1, true)
            if (!username.isNullOrEmpty()) userName = username
            val pw = this@PahoMqttLink.password; if (!pw.isNullOrEmpty()) this.password = pw.toCharArray()
        }
        client.setCallback(object : MqttCallbackExtended {
            override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                Log.i("Mqtt", "Verbunden mit $serverURI${if (reconnect) " (erneut)" else ""}")
                // Abos neu anlegen (cleanSession) und Discovery erneut senden
                handlers.keys.forEach { runCatching { client.subscribe(it, 0) } }
                Thread { runCatching { this@PahoMqttLink.onConnected?.invoke() } }.start()
            }
            override fun connectionLost(cause: Throwable?) { Log.w("Mqtt", "Verbindung verloren: ${cause?.message}") }
            override fun messageArrived(topic: String, message: MqttMessage) {
                // Nicht im Paho-Callback-Thread verarbeiten: Ein publish() von dort blockiert Paho.
                dispatcher.execute { deliver(topic, message) }
            }
            fun deliver(topic: String, message: MqttMessage) {
                handlers.forEach { (filter, h) ->
                    if (matches(filter, topic)) runCatching { h(topic, message.payload) }.onFailure { Log.w("Mqtt", "Fehler bei $topic: $it") }
                }
            }
            override fun deliveryComplete(token: IMqttDeliveryToken?) {}
        })
        Thread({
            while (!stopped && !client.isConnected) {
                try {
                    client.connect(opts)
                } catch (e: Exception) {
                    Log.w("Mqtt", "Verbindung zu $serverUri fehlgeschlagen: ${e.message}")
                    Thread.sleep(10_000)
                }
            }
        }, "mqtt-connect").apply { isDaemon = true }.start()
    }

    /** Senden im eigenen Thread: publish() wartet auf Paho und darf den Android-Hauptthread nicht blockieren. */
    private val sender = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "mqtt-send").apply { isDaemon = true } }

    override fun publish(topic: String, payload: ByteArray, retain: Boolean) {
        try {
            sender.execute {
                try { client.publish(topic, payload, 0, retain) } catch (e: Exception) { Log.d("Mqtt", "Senden fehlgeschlagen: ${e.message}") }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // getrennt
        }
    }

    override fun subscribe(topic: String, handler: (String, ByteArray) -> Unit) {
        handlers[topic] = handler
        if (client.isConnected) runCatching { client.subscribe(topic, 0) }
    }

    override fun disconnect() {
        stopped = true
        sender.shutdown()
        runCatching { sender.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS) }
        runCatching { client.disconnect(2000) }
        runCatching { client.close() }
        dispatcher.shutdown()
    }

    companion object {
        fun matches(filter: String, topic: String): Boolean {
            val f = filter.split('/'); val t = topic.split('/')
            for (i in f.indices) {
                if (f[i] == "#") return true
                if (i >= t.size) return false
                if (f[i] != "+" && f[i] != t[i]) return false
            }
            return f.size == t.size
        }
    }
}
