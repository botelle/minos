package org.botelle.minos.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.botelle.minos.data.FileDiff

data class ParsedLine(val text: String, val newLine: Int?)

/** Walks unified-diff hunks tracking right-side (new file) line numbers. */
fun parseDiffLines(diff: String): List<ParsedLine> {
    val out = mutableListOf<ParsedLine>()
    var newLine = 0
    var inHunk = false
    for (line in diff.lineSequence()) {
        when {
            line.startsWith("diff --git") -> {
                inHunk = false
                out.add(ParsedLine(line, null))
            }
            line.startsWith("@@") -> {
                val plus = line.indexOf('+')
                if (plus >= 0) {
                    val digits = line.drop(plus + 1).takeWhile { it.isDigit() }
                    digits.toIntOrNull()?.let { newLine = it; inHunk = true }
                }
                out.add(ParsedLine(line, null))
            }
            inHunk && (line.startsWith("+") || line.startsWith(" ") || line.isEmpty()) -> {
                out.add(ParsedLine(line, newLine))
                newLine++
            }
            else -> out.add(ParsedLine(line, null))
        }
    }
    return out
}

private fun diffLineColor(line: String): Color = when {
    line.startsWith("diff --git") || line.startsWith("+++") || line.startsWith("---") ->
        Color(0xFFD1A8FF)
    line.startsWith("@@") -> Color(0xFF78BFFF)
    line.startsWith("+") -> Color(0xFF40BA4F)
    line.startsWith("-") -> Color(0xFFF7524A)
    else -> Color(0xFFC9D1D9)
}

private val DiffBackground = Color(0xFF0D1217)

@Composable
fun DiffView(
    diff: String,
    modifier: Modifier = Modifier,
    onLineTap: ((Int, String) -> Unit)? = null,
) {
    val lines = remember(diff) { parseDiffLines(diff) }
    Column(
        modifier
            .background(DiffBackground, RoundedCornerShape(10.dp))
            .verticalScroll(rememberScrollState())
            .horizontalScroll(rememberScrollState())
            .padding(10.dp)
    ) {
        for (line in lines) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onLineTap != null) {
                    Text(
                        line.newLine?.toString() ?: "",
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFF8B949E),
                        modifier = Modifier.width(34.dp),
                    )
                }
                Text(
                    line.text.ifEmpty { " " },
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = diffLineColor(line.text),
                    softWrap = false,
                    modifier = if (line.newLine != null && onLineTap != null)
                        Modifier.clickable { onLineTap(line.newLine, line.text) }
                    else Modifier,
                )
            }
        }
    }
}

private fun statusGlyph(s: String): Pair<String, Color> = when (s) {
    "added" -> "+" to Color(0xFF2E7D32)
    "deleted" -> "−" to Color(0xFFC62828)
    "renamed" -> "→" to Color(0xFFEF6C00)
    else -> "·" to Color(0xFF1565C0)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MultiFileDiff(
    files: List<FileDiff>,
    onLineTap: ((String, Int, String) -> Unit)? = null,
) {
    val pager = rememberPagerState { files.size }
    var showList by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column {
        val current = files[pager.currentPage]
        val (glyph, color) = statusGlyph(current.status)
        Row(
            Modifier.fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(8.dp)
                )
                .clickable { showList = true }
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(glyph, color = color, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.width(8.dp))
            Text(
                current.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                "${pager.currentPage + 1} of ${files.size} ▾",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxWidth().height(380.dp),
            pageSpacing = 8.dp,
        ) { i ->
            val f = files[i]
            DiffView(
                f.diff,
                modifier = Modifier.fillMaxSize(),
                onLineTap = onLineTap?.let { tap -> { line, text -> tap(f.name, line, text) } },
            )
        }
        Text(
            if (onLineTap != null)
                "swipe ‹ › to change files · tap a line to comment on it"
            else "swipe ‹ › to change files",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }

    if (showList) {
        ModalBottomSheet(onDismissRequest = { showList = false }) {
            LazyColumn {
                files.forEachIndexed { i, f ->
                    item(key = f.name) {
                        val (glyph, color) = statusGlyph(f.status)
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    showList = false
                                    scope.launch { pager.scrollToPage(i) }
                                }
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(glyph, color = color, style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                f.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "+${f.additions} −${f.deletions}" +
                                    if (i == pager.currentPage) "  ✓" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
