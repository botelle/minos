package org.botelle.minos.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class ProxyException(message: String) : Exception(message)

/**
 * Client for a self-hosted minos proxy: a tiny server next to a private
 * Forgejo/Gitea, published through a Cloudflare Tunnel and gated by an
 * Access service token. Port of APIClient.swift.
 */
class ProxyClient(private val settings: Settings, private val tokens: TokenStore) {

    val baseURL: String? get() = settings.normalizedURL(settings.proxyBaseURL)
    val configured: Boolean get() = baseURL != null

    private fun request(path: String): Request.Builder {
        val base = baseURL ?: throw ProxyException("No proxy configured — add one in Settings.")
        val b = Request.Builder().url("$base/$path")
        val id = settings.proxyClientId
        val secret = tokens.load(TokenStore.PROXY_ACCESS_SECRET)
        if (id.isNotEmpty() && secret != null) {
            // Cloudflare Access service-token auth: no interactive login, ever.
            b.header("CF-Access-Client-Id", id)
            b.header("CF-Access-Client-Secret", secret)
        }
        return b
    }

    private suspend fun execute(req: Request): String {
        val resp = http.newCall(req).await()
        resp.use {
            // A rejected service token lands on Access's HTML login page (via 302).
            if (it.header("Content-Type", "")!!.contains("text/html")) {
                throw ProxyException(
                    "Got the Cloudflare Access login page instead of the proxy — " +
                        "check the service-token ID and secret."
                )
            }
            if (it.code != 200) {
                throw ProxyException(
                    if (it.code == 403) "Not authorized (check the service token / Access policy)."
                    else "Server error (${it.code})."
                )
            }
            return it.body!!.string()
        }
    }

    private suspend inline fun <reified T> get(path: String): T =
        json.decodeFromString(execute(request(path).build()))

    private suspend fun post(path: String, body: Map<String, String> = emptyMap()): ActionResult {
        val payload = json.encodeToString(body)
            .toRequestBody("application/json".toMediaType())
        return json.decodeFromString(execute(request(path).post(payload).build()))
    }

    @Serializable private data class PRList(val prs: List<PRSummary>)
    @Serializable private data class Health(val ok: Boolean)

    /** Confirms the proxy answers as JSON through the Access gate. */
    suspend fun validate() {
        val h: Health = get("healthz")
        if (!h.ok) throw ProxyException("Server error (0).")
    }

    suspend fun listPRs(state: String = "open"): List<PRSummary> =
        get<PRList>("api/prs?state=$state").prs

    suspend fun detail(pr: PRSummary): PRDetail =
        get("api/pr/${pr.repo}/${pr.number}")

    suspend fun comment(pr: PRSummary, text: String): ActionResult =
        post("api/pr/${pr.repo}/${pr.number}/comment", mapOf("comment" to text))

    suspend fun approve(pr: PRSummary): ActionResult =
        post("api/pr/${pr.repo}/${pr.number}/approve")

    suspend fun merge(pr: PRSummary): ActionResult =
        post("api/pr/${pr.repo}/${pr.number}/merge")

    /** Hand our UnifiedPush endpoint to minos so its webhooks can push
     *  new-PR alerts to this device. `sources` = forgejo,github subset. */
    suspend fun registerDevice(endpoint: String, sources: String): ActionResult =
        post("api/devices", mapOf("endpoint" to endpoint, "sources" to sources))

    suspend fun unregisterDevice(endpoint: String): ActionResult {
        val payload = json.encodeToString(mapOf("endpoint" to endpoint))
            .toRequestBody("application/json".toMediaType())
        return json.decodeFromString(execute(request("api/devices").delete(payload).build()))
    }
}
