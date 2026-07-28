package org.botelle.minos.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class PRSource {
    @SerialName("minos") MINOS,      // Forgejo via the minos proxy (Access service token)
    @SerialName("github") GITHUB,    // api.github.com directly (stored PAT)
    @SerialName("forgejo") FORGEJO,  // any Gitea-family server directly (stored token)
}

@Serializable
data class PRSummary(
    val repo: String,
    val number: Int,
    val title: String,
    val author: String,
    val additions: Int? = null,
    val deletions: Int? = null,
    val ci: String = "",
    val source: PRSource? = null,        // absent in minos-server JSON → MINOS
    val reviewRequested: Boolean? = null, // GitHub only: my review was requested
    val state: String? = null,            // open | closed; null → open
) {
    val src: PRSource get() = source ?: PRSource.MINOS
    val closed: Boolean get() = state == "closed"
    val id: String get() = "${src.name.lowercase()}:$repo#$number"
}

@Serializable
data class CheckRun(
    val name: String,
    val status: String,          // queued | in_progress | completed
    val conclusion: String? = null, // success | failure | …
    val summary: String? = null,
) {
    val failed: Boolean
        get() = conclusion in listOf("failure", "timed_out", "cancelled", "action_required")
}

@Serializable
data class ThreadItem(
    val id: Long,
    val author: String,
    val body: String,
    val kind: String,            // comment | approved | changes_requested | commented
    val date: String? = null,
)

@Serializable
data class FileDiff(
    val name: String,
    val status: String,          // added | modified | deleted | renamed
    val additions: Int,
    val deletions: Int,
    val diff: String,
)

@Serializable
data class PRDetail(
    val repo: String,
    val number: Int,
    val title: String,
    val author: String,
    val body: String,
    val base: String,
    val head: String,
    val ci: String,
    val mergeable: Boolean,
    val canMerge: Boolean,
    val diff: String,
    val diffTruncated: Boolean,
    val files: List<FileDiff>,
    // GitHub-only extras; absent in minos-server JSON
    val headSha: String? = null,
    val checks: List<CheckRun>? = null,
    val timeline: List<ThreadItem>? = null,
)

@Serializable
data class ActionResult(
    val ok: Boolean,
    val detail: String? = null,
)

/// Splits a raw unified diff into per-file sections with +/− counts.
/// Direct port of ForgejoClient.splitDiff on iOS.
fun splitDiff(raw: String): List<FileDiff> {
    val files = mutableListOf<FileDiff>()
    var name = ""
    var status = "modified"
    var adds = 0
    var dels = 0
    var lines = mutableListOf<String>()

    fun flush() {
        if (name.isEmpty()) return
        files.add(FileDiff(name, status, adds, dels, lines.joinToString("\n")))
    }

    for (line in raw.lineSequence()) {
        if (line.startsWith("diff --git ")) {
            flush()
            status = "modified"; adds = 0; dels = 0; lines = mutableListOf(line)
            name = line.substringAfter(" b/", missingDelimiterValue = line)
            continue
        }
        lines.add(line)
        when {
            line.startsWith("new file mode") -> status = "added"
            line.startsWith("deleted file mode") -> status = "deleted"
            line.startsWith("rename from") -> status = "renamed"
            line.startsWith("+") && !line.startsWith("+++") -> adds++
            line.startsWith("-") && !line.startsWith("---") -> dels++
        }
    }
    flush()
    return files
}
