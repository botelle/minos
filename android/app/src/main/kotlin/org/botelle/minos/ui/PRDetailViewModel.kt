package org.botelle.minos.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import org.botelle.minos.Graph
import org.botelle.minos.data.ActionResult
import org.botelle.minos.data.PRDetail
import org.botelle.minos.data.PRSource
import org.botelle.minos.data.PRSummary

class PRDetailViewModel(
    private val graph: Graph,
    val summary: PRSummary,
) : ViewModel() {

    var detail by mutableStateOf<PRDetail?>(null)
        private set
    var loading by mutableStateOf(true)
        private set
    var statusText by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var comment by mutableStateOf("")

    val readOnly: Boolean
        get() = when (summary.src) {
            PRSource.MINOS -> false
            PRSource.GITHUB -> !graph.github.hasToken
            PRSource.FORGEJO -> !graph.forgejo.hasToken
        }

    val defaultMergeMethod: String get() = graph.prService.defaultMergeMethod

    val canLineComment: Boolean
        get() = summary.src == PRSource.GITHUB && !readOnly && detail?.headSha != null

    init { load() }

    fun load() {
        viewModelScope.launch {
            try { detail = graph.prService.detail(summary) }
            catch (e: Exception) { statusText = e.message ?: e.toString() }
            loading = false
        }
    }

    private fun run(reloadAfter: Boolean = false, op: suspend () -> ActionResult) {
        viewModelScope.launch {
            busy = true
            try {
                val r = op()
                statusText = if (r.ok) "Done ✓" else "Refused: ${r.detail ?: "unknown"}"
                if (r.ok) comment = ""
                if (r.ok && reloadAfter) load()
            } catch (e: Exception) {
                statusText = e.message ?: e.toString()
            }
            busy = false
        }
    }

    fun sendComment() = run { graph.prService.comment(summary, comment) }
    fun approve() = run { graph.prService.approve(summary) }
    fun requestChanges() = run { graph.prService.requestChanges(summary, comment) }
    fun merge(method: String) = run(reloadAfter = true) { graph.prService.merge(summary, method) }

    /** Posts a line comment; invokes done(true) on success (sheet dismiss). */
    fun lineComment(path: String, line: Int, text: String, done: (Boolean) -> Unit) {
        val sha = detail?.headSha ?: return done(false)
        viewModelScope.launch {
            busy = true
            val ok = try {
                graph.prService.lineComment(summary, sha, path, line, text).ok
            } catch (e: Exception) {
                statusText = e.message ?: e.toString()
                false
            }
            busy = false
            done(ok)
        }
    }
}
