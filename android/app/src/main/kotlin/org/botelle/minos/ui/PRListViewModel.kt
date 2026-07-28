package org.botelle.minos.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import org.botelle.minos.Graph
import org.botelle.minos.data.GitHubClient
import org.botelle.minos.data.PRSource
import org.botelle.minos.data.PRSummary

class PRListViewModel(private val graph: Graph) : ViewModel() {

    var prs by mutableStateOf<List<PRSummary>>(emptyList())
        private set
    var loading by mutableStateOf(true)
        private set
    var errorText by mutableStateOf<String?>(null)
        private set
    var listState by mutableStateOf("open")
        private set

    init { load() }

    val configured: Boolean
        get() = graph.proxy.configured || graph.github.configured || graph.forgejo.configured

    fun setState(state: String) {
        if (state == listState) return
        listState = state
        loading = true
        prs = emptyList()
        load()
    }

    fun tryDemoRepo() {
        graph.settings.githubRepos = GitHubClient.DEMO_REPO
        loading = true
        load()
    }

    fun load() {
        viewModelScope.launch {
            try {
                prs = graph.prService.listPRs(listState)
                errorText = null
            } catch (e: Exception) {
                errorText = e.message ?: e.toString()
            }
            loading = false
        }
    }

    /** Same queue split as iOS: review requests first, then my PRs, then the rest. */
    data class Queue(
        val needsReview: List<PRSummary>,
        val mine: List<PRSummary>,
        val rest: List<PRSummary>,
    )

    val queue: Queue
        get() {
            val ghMe = graph.settings.githubLogin
            val fjMe = graph.settings.forgejoLogin
            val needs = mutableListOf<PRSummary>()
            val mine = mutableListOf<PRSummary>()
            val rest = mutableListOf<PRSummary>()
            for (pr in prs) {
                val me = if (pr.src == PRSource.FORGEJO) fjMe else ghMe
                when {
                    pr.reviewRequested == true -> needs.add(pr)
                    me.isNotEmpty() && pr.author == me -> mine.add(pr)
                    else -> rest.add(pr)
                }
            }
            return Queue(needs, mine, rest)
        }

    val closedByRepo: List<Pair<String, List<PRSummary>>>
        get() = prs.groupBy { it.repo }.toSortedMap().map { it.key to it.value }
}
