package org.botelle.minos.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class ForgejoException(message: String) : Exception(message)

/**
 * Direct client for any Gitea-family server (Forgejo, Gitea, Codeberg).
 * The token lives in the Keystore-backed TokenStore and is sent only to the
 * user's server. Port of ForgejoClient.swift.
 */
class ForgejoClient(private val settings: Settings, private val tokens: TokenStore) {

    val hasToken: Boolean get() = tokens.has(TokenStore.FORGEJO_PAT)

    /** Active when a server is set and there's anything to list. Public
     *  instances (e.g. codeberg.org) work read-only without a token. */
    val configured: Boolean get() = baseURL != null && repos.isNotEmpty()

    val baseURL: String? get() = settings.normalizedURL(settings.forgejoBaseURL)
    val repos: List<String> get() = settings.repoList(settings.forgejoRepos)

    private suspend fun request(method: String, path: String,
                                body: Map<String, String>? = null): ByteArray {
        val base = baseURL
            ?: throw ForgejoException("No Gitea/Forgejo server set — add one in Settings.")
        val token = tokens.load(TokenStore.FORGEJO_PAT)
        if (method != "GET" && token == null) {
            throw ForgejoException("No server token — add one in Settings.")
        }
        val b = Request.Builder().url("$base/api/v1$path").header("Accept", "application/json")
        if (token != null) b.header("Authorization", "token $token")
        if (body != null) {
            val payload = JsonObject(body.mapValues { JsonPrimitive(it.value) }).toString()
            b.method(method, payload.toRequestBody("application/json".toMediaType()))
        } else if (method != "GET") {
            b.method(method, ByteArray(0).toRequestBody(null))
        }
        val resp = http.newCall(b.build()).await()
        resp.use {
            val data = it.body!!.bytes()
            if (it.code !in 200..299) throw statusError(it.code, message(data))
            return data
        }
    }

    private fun message(data: ByteArray): String = runCatching {
        json.decodeFromString<FJMessage>(data.decodeToString()).message
    }.getOrDefault("")

    private fun statusError(code: Int, msg: String) = ForgejoException(
        when {
            code == 401 -> "The server rejected the token (expired or revoked?)."
            code == 403 && "scope" in msg ->
                "Token is missing a scope. It needs: read:user, read/write:repository, " +
                    "read/write:issue. $msg"
            code == 403 -> "Not permitted. $msg"
            else -> "Server error $code. $msg"
        }
    )

    private suspend inline fun <reified T> get(path: String): T =
        json.decodeFromString(request("GET", path).decodeToString())

    // MARK: - Gitea payloads

    @Serializable private data class FJMessage(val message: String = "")
    @Serializable private data class FJUser(val login: String)
    @Serializable private data class FJBranch(val ref: String, val sha: String)
    @Serializable private data class FJPull(
        val number: Int,
        val title: String,
        val body: String? = null,
        val user: FJUser,
        val base: FJBranch,
        val head: FJBranch,
        val mergeable: Boolean? = null,
        val requestedReviewers: List<FJUser>? = null,
    )
    @Serializable private data class FJCombinedStatus(
        val state: String? = null,       // pending | success | error | failure | warning | ""
        val statuses: List<Status>? = null,
    ) {
        @Serializable data class Status(
            val context: String? = null,
            val status: String? = null,  // Gitea calls the state "status" per entry
            val description: String? = null,
        )
    }
    @Serializable private data class FJComment(
        val id: Long,
        val user: FJUser,
        val body: String? = null,
        val createdAt: String? = null,
    )
    @Serializable private data class FJReview(
        val id: Long,
        val user: FJUser? = null,
        val body: String? = null,
        val state: String,               // APPROVED | REQUEST_CHANGES | COMMENT | PENDING | …
        val submittedAt: String? = null,
    )

    /** Validates the token; returns the login it belongs to.
     *  Needs the read:user scope — the error message says so if it's missing. */
    suspend fun validate(): String = get<FJUser>("/user").login

    suspend fun listPRs(state: String = "open"): List<PRSummary> {
        val me = settings.forgejoLogin
        val query = if (state == "closed")
            "state=closed&sort=recentupdate&limit=20" else "state=open&limit=50"
        val out = mutableListOf<PRSummary>()
        for (repo in repos) {
            val pulls: List<FJPull> = get("/repos/$repo/pulls?$query")
            for (p in pulls) {
                val requested = (p.requestedReviewers ?: emptyList()).any { it.login == me }
                out.add(PRSummary(
                    repo = repo, number = p.number, title = p.title,
                    author = p.user.login, ci = "", source = PRSource.FORGEJO,
                    reviewRequested = requested, state = state,
                ))
            }
        }
        return out
    }

    private suspend fun checkRuns(repo: String, sha: String): Pair<String, List<CheckRun>> {
        val combined: FJCombinedStatus = get("/repos/$repo/commits/$sha/status")
        val runs = (combined.statuses ?: emptyList()).map { s ->
            val state = s.status ?: ""
            val done = state != "pending"
            CheckRun(
                name = s.context ?: "check",
                status = if (done) "completed" else "in_progress",
                conclusion = if (done) (if (state == "error") "failure" else state) else null,
                summary = s.description,
            )
        }
        return (combined.state ?: "") to runs
    }

    private suspend fun timeline(pr: PRSummary): List<ThreadItem> {
        val comments: List<FJComment> = get("/repos/${pr.repo}/issues/${pr.number}/comments")
        val reviews: List<FJReview> = get("/repos/${pr.repo}/pulls/${pr.number}/reviews")
        val items = comments.map {
            ThreadItem(it.id, it.user.login, it.body ?: "", "comment", it.createdAt)
        }.toMutableList()
        for (r in reviews) {
            val body = r.body ?: ""
            val kind = when (r.state) {
                "APPROVED" -> "approved"
                "REQUEST_CHANGES" -> "changes_requested"
                "COMMENT" -> "commented"
                else -> continue   // PENDING / REQUEST_REVIEW / UNKNOWN — noise here
            }
            if (kind == "commented" && body.isEmpty()) continue
            items.add(ThreadItem(r.id, r.user?.login ?: "?", body, kind, r.submittedAt))
        }
        return items.sortedBy { it.date ?: "" }
    }

    suspend fun detail(pr: PRSummary): PRDetail {
        val p: FJPull = get("/repos/${pr.repo}/pulls/${pr.number}")
        val rawDiff = request("GET", "/repos/${pr.repo}/pulls/${pr.number}.diff").decodeToString()
        val (ciState, runs) = runCatching { checkRuns(pr.repo, p.head.sha) }
            .getOrDefault("" to emptyList())
        val ci = if (ciState == "warning") "pending" else ciState
        val thread = runCatching { timeline(pr) }.getOrDefault(emptyList())
        val mergeable = p.mergeable ?: false
        return PRDetail(
            repo = pr.repo, number = p.number, title = p.title,
            author = p.user.login, body = p.body ?: "",
            base = p.base.ref, head = p.head.ref, ci = ci,
            mergeable = mergeable,
            canMerge = mergeable && ci !in listOf("failure", "error", "pending"),
            diff = rawDiff, diffTruncated = false, files = splitDiff(rawDiff),
            headSha = p.head.sha, checks = runs, timeline = thread,
        )
    }

    suspend fun comment(pr: PRSummary, text: String): ActionResult {
        request("POST", "/repos/${pr.repo}/issues/${pr.number}/comments",
            mapOf("body" to text))
        return ActionResult(ok = true)
    }

    suspend fun approve(pr: PRSummary): ActionResult {
        request("POST", "/repos/${pr.repo}/pulls/${pr.number}/reviews",
            mapOf("event" to "APPROVED"))
        return ActionResult(ok = true)
    }

    suspend fun requestChanges(pr: PRSummary, text: String): ActionResult {
        request("POST", "/repos/${pr.repo}/pulls/${pr.number}/reviews",
            mapOf("event" to "REQUEST_CHANGES", "body" to text))
        return ActionResult(ok = true)
    }

    suspend fun merge(pr: PRSummary, method: String): ActionResult {
        request("POST", "/repos/${pr.repo}/pulls/${pr.number}/merge",
            mapOf("Do" to method))
        return ActionResult(ok = true)
    }
}
