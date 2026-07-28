package org.botelle.minos.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class GitHubException(message: String) : Exception(message)

/**
 * Direct client for api.github.com. The PAT lives in the Keystore-backed
 * TokenStore and never touches the minos server — GitHub actions happen as
 * the token's owner. Port of GitHubClient.swift.
 */
class GitHubClient(private val settings: Settings, private val tokens: TokenStore) {

    companion object {
        /** A public demo repo with steady PR traffic — used by "Try a demo repository". */
        const val DEMO_REPO = "apple/swift-nio"
    }

    val hasToken: Boolean get() = tokens.has(TokenStore.GITHUB_PAT)

    /** The GitHub feed is active if there's anything to list. Without a token,
     *  public repos still work read-only (60 unauthenticated requests/hour). */
    val configured: Boolean get() = hasToken || repos.isNotEmpty()

    val repos: List<String> get() = settings.repoList(settings.githubRepos)

    private suspend fun request(method: String, path: String,
                                body: Map<String, Any>? = null): ByteArray {
        val pat = tokens.load(TokenStore.GITHUB_PAT)
        if (method != "GET" && pat == null) {
            throw GitHubException("No GitHub token — add one in Settings.")
        }
        val b = Request.Builder().url("https://api.github.com$path")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
        if (pat != null) b.header("Authorization", "Bearer $pat")
        if (body != null) {
            val payload = JsonObject(body.mapValues { (_, v) ->
                when (v) {
                    is Number -> JsonPrimitive(v)
                    else -> JsonPrimitive(v.toString())
                }
            }).toString()
            b.method(method, payload.toRequestBody("application/json".toMediaType()))
        } else if (method != "GET") {
            b.method(method, ByteArray(0).toRequestBody(null))
        }
        val resp = http.newCall(b.build()).await()
        resp.use {
            val data = it.body!!.bytes()
            if (it.code !in 200..299) {
                val msg = runCatching {
                    json.decodeFromString<GHMessage>(data.decodeToString()).message
                }.getOrDefault("")
                throw GitHubException(
                    when (it.code) {
                        401 -> "GitHub rejected the token (expired or revoked?)."
                        403 -> "GitHub: not permitted. $msg"
                        else -> "GitHub error ${it.code}. $msg"
                    }
                )
            }
            return data
        }
    }

    private suspend inline fun <reified T> get(path: String): T =
        json.decodeFromString(request("GET", path).decodeToString())

    // MARK: - GitHub payloads

    @Serializable private data class GHMessage(val message: String = "")
    @Serializable private data class GHUser(val login: String)
    @Serializable private data class GHRef(val ref: String, val sha: String)
    @Serializable private data class GHPull(
        val number: Int,
        val title: String,
        val body: String? = null,
        val user: GHUser,
        val base: GHRef,
        val head: GHRef,
        val mergeable: Boolean? = null,
        val additions: Int? = null,
        val deletions: Int? = null,
        val requestedReviewers: List<GHUser>? = null,
    )
    @Serializable private data class GHFile(
        val filename: String,
        val status: String,
        val additions: Int,
        val deletions: Int,
        val patch: String? = null,
    )
    @Serializable private data class GHCheckRuns(
        val totalCount: Int = 0,
        val checkRuns: List<Run> = emptyList(),
    ) {
        @Serializable data class Output(val title: String? = null, val summary: String? = null)
        @Serializable data class Run(
            val name: String,
            val status: String,
            val conclusion: String? = null,
            val output: Output? = null,
        )
    }
    @Serializable private data class GHComment(
        val id: Long,
        val user: GHUser,
        val body: String? = null,
        val createdAt: String? = null,
    )
    @Serializable private data class GHReview(
        val id: Long,
        val user: GHUser,
        val body: String? = null,
        val state: String,
        val submittedAt: String? = null,
    )

    /** Validates the PAT; returns the GitHub login it belongs to. */
    suspend fun validate(): String = get<GHUser>("/user").login

    suspend fun listPRs(state: String = "open"): List<PRSummary> {
        val me = settings.githubLogin
        val query = if (state == "closed")
            "state=closed&sort=updated&direction=desc&per_page=20" else "state=open&per_page=50"
        val out = mutableListOf<PRSummary>()
        for (repo in repos) {
            val pulls: List<GHPull> = get("/repos/$repo/pulls?$query")
            for (p in pulls) {
                val requested = (p.requestedReviewers ?: emptyList()).any { it.login == me }
                out.add(PRSummary(
                    repo = repo, number = p.number, title = p.title,
                    author = p.user.login, ci = "", source = PRSource.GITHUB,
                    reviewRequested = requested, state = state,
                ))
            }
        }
        return out
    }

    private suspend fun checkRuns(repo: String, sha: String): List<CheckRun> {
        val checks: GHCheckRuns = get("/repos/$repo/commits/$sha/check-runs?per_page=100")
        return checks.checkRuns.map {
            CheckRun(it.name, it.status, it.conclusion,
                it.output?.summary ?: it.output?.title)
        }
    }

    private fun ciState(runs: List<CheckRun>): String = when {
        runs.isEmpty() -> ""
        runs.any { it.status != "completed" } -> "pending"
        runs.any { it.failed } -> "failure"
        else -> "success"
    }

    private suspend fun timeline(pr: PRSummary): List<ThreadItem> {
        val comments: List<GHComment> =
            get("/repos/${pr.repo}/issues/${pr.number}/comments?per_page=100")
        val reviews: List<GHReview> =
            get("/repos/${pr.repo}/pulls/${pr.number}/reviews?per_page=100")
        val items = comments.map {
            ThreadItem(it.id, it.user.login, it.body ?: "", "comment", it.createdAt)
        }.toMutableList()
        for (r in reviews) {
            val body = r.body ?: ""
            // Bodiless COMMENTED reviews are just containers for line comments — noise here.
            if (r.state == "COMMENTED" && body.isEmpty()) continue
            items.add(ThreadItem(r.id, r.user.login, body, r.state.lowercase(), r.submittedAt))
        }
        return items.sortedBy { it.date ?: "" }
    }

    suspend fun detail(pr: PRSummary): PRDetail {
        val p: GHPull = get("/repos/${pr.repo}/pulls/${pr.number}")
        val ghFiles: List<GHFile> = get("/repos/${pr.repo}/pulls/${pr.number}/files?per_page=100")
        val runs = runCatching { checkRuns(pr.repo, p.head.sha) }.getOrDefault(emptyList())
        val ci = ciState(runs)
        val thread = runCatching { timeline(pr) }.getOrDefault(emptyList())
        val files = ghFiles.map {
            FileDiff(
                name = it.filename,
                status = if (it.status == "removed") "deleted" else it.status,
                additions = it.additions, deletions = it.deletions,
                diff = it.patch ?: "(binary or too large — no text diff)",
            )
        }
        val mergeable = p.mergeable ?: false
        return PRDetail(
            repo = pr.repo, number = p.number, title = p.title,
            author = p.user.login, body = p.body ?: "",
            base = p.base.ref, head = p.head.ref, ci = ci,
            mergeable = mergeable,
            canMerge = mergeable && ci != "failure" && ci != "pending",
            diff = files.joinToString("\n") { it.diff },
            diffTruncated = false, files = files,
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
            mapOf("event" to "APPROVE"))
        return ActionResult(ok = true)
    }

    suspend fun requestChanges(pr: PRSummary, text: String): ActionResult {
        request("POST", "/repos/${pr.repo}/pulls/${pr.number}/reviews",
            mapOf("event" to "REQUEST_CHANGES", "body" to text))
        return ActionResult(ok = true)
    }

    /** Comments on a specific line of the new (RIGHT) side of a file's diff. */
    suspend fun lineComment(pr: PRSummary, headSha: String, path: String,
                            line: Int, text: String): ActionResult {
        request("POST", "/repos/${pr.repo}/pulls/${pr.number}/comments",
            mapOf("body" to text, "commit_id" to headSha,
                "path" to path, "line" to line, "side" to "RIGHT"))
        return ActionResult(ok = true)
    }

    suspend fun merge(pr: PRSummary, method: String): ActionResult {
        request("PUT", "/repos/${pr.repo}/pulls/${pr.number}/merge",
            mapOf("merge_method" to method))
        return ActionResult(ok = true)
    }
}
