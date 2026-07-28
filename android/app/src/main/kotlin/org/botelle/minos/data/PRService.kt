package org.botelle.minos.data

/**
 * Routes PR operations to the right backend: the minos proxy (Forgejo) or
 * GitHub/Forgejo directly. The list view shows all feeds merged.
 * Port of PRService.swift; device push registration lands with the FCM work.
 */
class PRService(
    private val settings: Settings,
    private val proxy: ProxyClient,
    private val github: GitHubClient,
    private val forgejo: ForgejoClient,
) {

    suspend fun listPRs(state: String = "open"): List<PRSummary> {
        val prs = mutableListOf<PRSummary>()
        var firstError: Exception? = null
        if (proxy.configured) {
            try { prs += proxy.listPRs(state) }
            catch (e: Exception) { firstError = e }
        }
        if (github.configured) {
            try { prs += github.listPRs(state) }
            catch (e: Exception) { if (firstError == null) firstError = e }
        }
        if (forgejo.configured) {
            try { prs += forgejo.listPRs(state) }
            catch (e: Exception) { if (firstError == null) firstError = e }
        }
        // Surface an error only when it left us with nothing to show.
        if (prs.isEmpty()) firstError?.let { throw it }
        return prs
    }

    suspend fun detail(pr: PRSummary): PRDetail = when (pr.src) {
        PRSource.MINOS -> proxy.detail(pr)
        PRSource.GITHUB -> github.detail(pr)
        PRSource.FORGEJO -> forgejo.detail(pr)
    }

    suspend fun comment(pr: PRSummary, text: String): ActionResult = when (pr.src) {
        PRSource.MINOS -> proxy.comment(pr, text)
        PRSource.GITHUB -> github.comment(pr, text)
        PRSource.FORGEJO -> forgejo.comment(pr, text)
    }

    suspend fun approve(pr: PRSummary): ActionResult = when (pr.src) {
        PRSource.MINOS -> proxy.approve(pr)
        PRSource.GITHUB -> github.approve(pr)
        PRSource.FORGEJO -> forgejo.approve(pr)
    }

    /** The Settings-selected default; overridable per merge. */
    val defaultMergeMethod: String get() = settings.mergeMethod

    suspend fun merge(pr: PRSummary, method: String? = null): ActionResult = when (pr.src) {
        PRSource.MINOS -> proxy.merge(pr)   // proxy picks the method
        PRSource.GITHUB -> github.merge(pr, method ?: defaultMergeMethod)
        PRSource.FORGEJO -> forgejo.merge(pr, method ?: defaultMergeMethod)
    }

    suspend fun requestChanges(pr: PRSummary, text: String): ActionResult = when (pr.src) {
        PRSource.MINOS -> ActionResult(ok = false, detail = "Not available via the proxy yet.")
        PRSource.GITHUB -> github.requestChanges(pr, text)
        PRSource.FORGEJO -> forgejo.requestChanges(pr, text)
    }

    suspend fun lineComment(pr: PRSummary, headSha: String, path: String,
                            line: Int, text: String): ActionResult = when (pr.src) {
        PRSource.GITHUB -> github.lineComment(pr, headSha, path, line, text)
        else -> ActionResult(ok = false, detail = "Line comments are GitHub-only for now.")
    }
}
