package org.botelle.minos.push

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.botelle.minos.data.json
import org.botelle.minos.graph
import org.unifiedpush.android.connector.MessagingReceiver

@Serializable
private data class PushPayload(
    val title: String = "Minos",
    val body: String = "",
    val url: String = "",
)

/** UnifiedPush callbacks: the distributor hands us an endpoint URL (which we
 *  register with the minos proxy) and later delivers webhook payloads. */
class PushReceiver : MessagingReceiver() {

    override fun onNewEndpoint(context: Context, endpoint: String, instance: String) {
        val graph = context.graph
        graph.settings.upEndpoint = endpoint
        if (!graph.proxy.configured) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                graph.proxy.registerDevice(endpoint, graph.pushSources)
            } catch (_: Exception) {
                // Registration retries next time Settings enables push.
            } finally {
                pending.finish()
            }
        }
    }

    override fun onMessage(context: Context, message: ByteArray, instance: String) {
        val payload = try {
            json.decodeFromString<PushPayload>(message.decodeToString())
        } catch (_: Exception) {
            PushPayload(body = message.decodeToString())
        }
        Notifications.show(context, payload.title, payload.body, payload.url)
    }

    override fun onRegistrationFailed(context: Context, instance: String) {
        context.graph.settings.upEndpoint = ""
    }

    override fun onUnregistered(context: Context, instance: String) {
        context.graph.settings.upEndpoint = ""
    }
}
