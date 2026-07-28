package org.botelle.minos.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.botelle.minos.data.CheckRun
import org.botelle.minos.data.PRSource
import org.botelle.minos.data.ThreadItem

private val mergeMethods = listOf(
    "merge" to "Merge commit", "squash" to "Squash & merge", "rebase" to "Rebase & merge",
)

private data class LineTarget(val file: String, val line: Int, val text: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PRDetailScreen(vm: PRDetailViewModel, onBack: () -> Unit) {
    val scroll = rememberScrollState()
    var confirmMerge by remember { mutableStateOf<String?>(null) }
    var mergeMenu by remember { mutableStateOf(false) }
    var lineTarget by remember { mutableStateOf<LineTarget?>(null) }

    // Action results render above the fold — bring them into view.
    LaunchedEffect(vm.statusText) {
        if (vm.statusText != null) scroll.animateScrollTo(0)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("${vm.summary.repo} #${vm.summary.number}") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        }
    ) { padding ->
        val d = vm.detail
        if (vm.loading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (d == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(vm.statusText ?: "Couldn't load this pull request.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(32.dp))
            }
        } else {
            Column(
                Modifier.padding(padding).fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(d.title, style = MaterialTheme.typography.titleMedium)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("by ${d.author}", style = MaterialTheme.typography.labelSmall)
                    CIBadge(d.ci)
                    Text("${d.base} ← ${d.head}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                vm.statusText?.let { s ->
                    Text(
                        s,
                        style = MaterialTheme.typography.bodyMedium
                            .copy(fontWeight = FontWeight.Medium),
                        modifier = Modifier.fillMaxWidth()
                            .background(Color(0x26FFC107), RoundedCornerShape(8.dp))
                            .padding(10.dp),
                    )
                }

                if (d.body.isNotEmpty()) {
                    Text(d.body, style = MaterialTheme.typography.bodyMedium)
                }

                d.checks?.takeIf { it.isNotEmpty() }?.let { ChecksSection(it) }
                d.timeline?.takeIf { it.isNotEmpty() }?.let { ThreadSection(it) }

                if (vm.readOnly) {
                    Text(
                        "Read-only — add a GitHub token in Settings to comment, approve, or merge.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    ActionsSection(
                        vm = vm,
                        canMerge = d.canMerge,
                        onMergeTap = { confirmMerge = vm.defaultMergeMethod },
                        onMergeHold = { mergeMenu = true },
                        mergeMenu = mergeMenu,
                        onMergeMenuDismiss = { mergeMenu = false },
                        onMergeMethod = { confirmMerge = it; mergeMenu = false },
                    )
                    if (vm.summary.closed) {
                        Text("This pull request is closed — only commenting is available.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else if (vm.summary.src != PRSource.MINOS) {
                        Text("Changes = request changes (uses the comment above). " +
                            "Hold Merge to pick a method.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!vm.summary.closed && !d.canMerge) {
                        Text("Merge disabled: CI ${d.ci.ifEmpty { "none" }}, " +
                            "mergeable ${if (d.mergeable) "yes" else "no"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (d.diffTruncated) {
                    Text("Diff truncated — full diff in Forgejo.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                val lineTap: ((String, Int, String) -> Unit)? =
                    if (vm.canLineComment) {
                        { file, line, text -> lineTarget = LineTarget(file, line, text) }
                    } else null
                if (d.files.size > 1) {
                    MultiFileDiff(d.files, onLineTap = lineTap)
                } else if (d.files.size == 1) {
                    val f = d.files[0]
                    DiffView(
                        f.diff,
                        modifier = Modifier.fillMaxWidth().height(380.dp),
                        onLineTap = lineTap?.let { tap -> { l, t -> tap(f.name, l, t) } },
                    )
                } else {
                    DiffView(d.diff, modifier = Modifier.fillMaxWidth().height(380.dp))
                }
            }
        }
    }

    confirmMerge?.let { method ->
        val label = mergeMethods.firstOrNull { it.first == method }?.second ?: method
        AlertDialog(
            onDismissRequest = { confirmMerge = null },
            title = {
                Text(if (vm.summary.src != PRSource.MINOS)
                    "$label — merge this pull request?"
                else "Merge this pull request?")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmMerge = null
                    vm.merge(method)
                }) { Text("Merge into ${vm.detail?.base ?: "main"}") }
            },
            dismissButton = {
                TextButton(onClick = { confirmMerge = null }) { Text("Cancel") }
            },
        )
    }

    lineTarget?.let { target ->
        LineCommentSheet(
            file = target.file, line = target.line, lineText = target.text,
            busy = vm.busy,
            onDismiss = { lineTarget = null },
            onSend = { text, onFail ->
                vm.lineComment(target.file, target.line, text) { ok ->
                    if (ok) lineTarget = null else onFail()
                }
            },
        )
    }
}

@Composable
private fun ActionsSection(
    vm: PRDetailViewModel,
    canMerge: Boolean,
    onMergeTap: () -> Unit,
    onMergeHold: () -> Unit,
    mergeMenu: Boolean,
    onMergeMenuDismiss: () -> Unit,
    onMergeMethod: (String) -> Unit,
) {
    val commentEmpty = vm.comment.trim().isEmpty()
    OutlinedTextField(
        value = vm.comment,
        onValueChange = { vm.comment = it },
        placeholder = { Text("Optional comment…") },
        minLines = 2, maxLines = 4,
        modifier = Modifier.fillMaxWidth(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = { vm.sendComment() },
            enabled = !vm.busy && !commentEmpty,
        ) { Text("Comment") }
        OutlinedButton(
            onClick = { vm.approve() },
            enabled = !vm.busy && !vm.summary.closed,
        ) { Text("Approve", color = Color(0xFF2E7D32)) }
        if (vm.summary.src != PRSource.MINOS) {
            OutlinedButton(
                onClick = { vm.requestChanges() },
                enabled = !vm.busy && !commentEmpty && !vm.summary.closed,
            ) { Text("Changes", color = Color(0xFFEF6C00)) }
        }
        Box {
            Button(
                onClick = onMergeTap,
                enabled = !vm.busy && canMerge && !vm.summary.closed,
            ) { Text(if (vm.summary.src != PRSource.MINOS) "Merge ▾" else "Merge") }
            if (vm.summary.src != PRSource.MINOS) {
                // Long-press parity: the ▾ affordance opens the method menu via
                // a second tap zone — Compose Buttons have no primaryAction menu.
                DropdownMenu(expanded = mergeMenu, onDismissRequest = onMergeMenuDismiss) {
                    mergeMethods.forEach { (method, label) ->
                        DropdownMenuItem(text = { Text(label) },
                            onClick = { onMergeMethod(method) })
                    }
                }
            }
        }
        if (vm.summary.src != PRSource.MINOS) {
            IconButton(onClick = onMergeHold, enabled = !vm.busy && canMerge) {
                Text("⋮", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun ChecksSection(checks: List<CheckRun>) {
    val anyFailed = checks.any { it.failed }
    var expanded by remember { mutableStateOf(anyFailed) }
    Column {
        Row(
            Modifier.clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(if (anyFailed) "✕" else "✓",
                color = if (anyFailed) Color(0xFFC62828) else Color(0xFF2E7D32),
                fontWeight = FontWeight.Bold)
            Text("${checks.size} check${if (checks.size == 1) "" else "s"}",
                style = MaterialTheme.typography.titleSmall)
            Text(if (expanded) "▴" else "▾",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (expanded) {
            Column(
                Modifier.padding(top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (run in checks) {
                    Column {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val (glyph, color) = when {
                                run.status != "completed" -> "◷" to Color(0xFFEF6C00)
                                run.failed -> "✕" to Color(0xFFC62828)
                                else -> "✓" to Color(0xFF2E7D32)
                            }
                            Text(glyph, color = color,
                                style = MaterialTheme.typography.labelMedium)
                            Text(run.name, maxLines = 1,
                                style = MaterialTheme.typography.labelMedium)
                        }
                        if (run.failed && !run.summary.isNullOrEmpty()) {
                            Text(run.summary, maxLines = 4,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 20.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThreadSection(items: List<ThreadItem>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Conversation", style = MaterialTheme.typography.titleSmall)
        for (item in items) {
            Column(
                Modifier.fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        RoundedCornerShape(8.dp)
                    )
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val (glyph, color) = when (item.kind) {
                        "approved" -> "✓" to Color(0xFF2E7D32)
                        "changes_requested" -> "!" to Color(0xFFEF6C00)
                        else -> "💬" to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(glyph, color = color, style = MaterialTheme.typography.labelMedium)
                    Text(item.author, fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelMedium)
                    Text(
                        when (item.kind) {
                            "approved" -> "approved"
                            "changes_requested" -> "requested changes"
                            "commented" -> "reviewed"
                            else -> "commented"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (item.body.isNotEmpty()) {
                    Text(item.body, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LineCommentSheet(
    file: String,
    line: Int,
    lineText: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSend: (String, onFail: () -> Unit) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("$file:$line",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                lineText,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant,
                        RoundedCornerShape(8.dp)
                    )
                    .padding(8.dp),
            )
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("Comment on this line…") },
                minLines = 3, maxLines = 8,
                modifier = Modifier.fillMaxWidth(),
            )
            errorText?.let {
                Text(it, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error)
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Button(
                    onClick = {
                        onSend(text) { errorText = "Couldn't post the comment." }
                    },
                    enabled = !busy && text.trim().isNotEmpty(),
                ) { Text(if (busy) "Sending…" else "Send") }
            }
        }
    }
}
