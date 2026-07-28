package org.botelle.minos.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.botelle.minos.data.PRSource
import org.botelle.minos.data.PRSummary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PRListScreen(
    vm: PRListViewModel,
    onOpenPR: (PRSummary) -> Unit,
    onOpenSettings: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Minos") },
                navigationIcon = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                },
                actions = {
                    IconButton(onClick = { vm.load() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                },
            )
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (vm.configured) {
                SingleChoiceSegmentedButtonRow(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                ) {
                    listOf("open" to "Open", "closed" to "Closed").forEachIndexed { i, (tag, label) ->
                        SegmentedButton(
                            selected = vm.listState == tag,
                            onClick = { vm.setState(tag) },
                            shape = SegmentedButtonDefaults.itemShape(index = i, count = 2),
                        ) { Text(label) }
                    }
                }
            }
            when {
                vm.loading -> Centered { CircularProgressIndicator() }
                vm.errorText != null -> Unavailable(
                    "Can't load pull requests", vm.errorText ?: "")
                vm.prs.isEmpty() && vm.configured -> Unavailable(
                    if (vm.listState == "closed") "No closed pull requests"
                    else "No open pull requests",
                    if (vm.listState == "closed") "Nothing has been merged or closed yet."
                    else "Nothing waiting on you. 🎉")
                vm.prs.isEmpty() -> Onboarding(
                    onOpenSettings = onOpenSettings,
                    onDemo = { vm.tryDemoRepo() })
                else -> PRList(vm, onOpenPR)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PRList(vm: PRListViewModel, onOpenPR: (PRSummary) -> Unit) {
    PullToRefreshBox(isRefreshing = false, onRefresh = { vm.load() }) {
        LazyColumn(Modifier.fillMaxSize()) {
            if (vm.listState == "closed") {
                for ((repo, items) in vm.closedByRepo) {
                    item(key = "header:$repo") { SectionHeader("$repo (${items.size})") }
                    items.forEach { pr ->
                        item(key = pr.id) { PRRow(pr) { onOpenPR(pr) } }
                    }
                }
            } else {
                val q = vm.queue
                val bare = q.needsReview.isEmpty() && q.mine.isEmpty()
                prSection("Needs your review", q.needsReview, onOpenPR)
                prSection("Yours", q.mine, onOpenPR)
                prSection(if (bare) null else "Open", q.rest, onOpenPR)
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.prSection(
    title: String?,
    items: List<PRSummary>,
    onOpenPR: (PRSummary) -> Unit,
) {
    if (items.isEmpty()) return
    if (title != null) item(key = "header:$title") { SectionHeader(title) }
    items.forEach { pr ->
        item(key = pr.id) { PRRow(pr) { onOpenPR(pr) } }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun PRRow(pr: PRSummary, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        headlineContent = {
            Text(pr.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall)
        },
        supportingContent = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val glyph = when (pr.src) {
                    PRSource.GITHUB -> "🐱"
                    PRSource.FORGEJO -> "☕"   // Gitea's logo is a cup of tea.
                    PRSource.MINOS -> null
                }
                if (glyph != null) Text(glyph, style = MaterialTheme.typography.labelSmall)
                Text("${pr.repo} #${pr.number}", style = MaterialTheme.typography.labelSmall)
                CIBadge(pr.ci)
                if (pr.additions != null && pr.deletions != null) {
                    Text("+${pr.additions} −${pr.deletions}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("by ${pr.author}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
}

@Composable
fun CIBadge(state: String) {
    val color = when (state) {
        "success" -> Color(0xFF2E7D32)
        "failure", "error" -> Color(0xFFC62828)
        "", "none" -> Color.Gray
        else -> Color(0xFFEF6C00)
    }
    Text(
        "CI: ${state.ifEmpty { "none" }}",
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
        color = color,
        modifier = Modifier
            .background(color.copy(alpha = 0.15f), CircleShape)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}

@Composable
private fun Unavailable(title: String, detail: String) {
    Centered {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.width(0.dp))
        Text(
            detail,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun Onboarding(onOpenSettings: () -> Unit, onDemo: () -> Unit) {
    Centered {
        Text("Welcome to Minos", style = MaterialTheme.typography.titleMedium)
        Text(
            "Review, comment on, and merge pull requests from your phone. " +
                "Add a GitHub token and your repositories in Settings — or browse " +
                "a public repo first.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 32.dp, vertical = 12.dp),
        )
        Button(onClick = onOpenSettings) { Text("Open Settings") }
        TextButton(onClick = onDemo) { Text("Try a demo repository") }
    }
}
