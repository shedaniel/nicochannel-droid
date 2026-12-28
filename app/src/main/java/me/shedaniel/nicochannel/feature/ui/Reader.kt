@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package me.shedaniel.nicochannel.feature.ui

import android.graphics.Typeface
import android.text.style.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.shedaniel.nicochannel.R

private sealed interface Block {
    data class Paragraph(val text: AnnotatedString) : Block
    data class Image(val url: String) : Block
}

// Keep the platform parser's text offsets, replacing each image span with a Coil block.
// Ignore publisher foreground/background colors so the reader follows the active theme.
private fun parseArticle(html: String, linkColor: Color): List<Block> = buildList {
    val body = HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_COMPACT)
    fun paragraph(start: Int, end: Int) {
        if (start >= end || body.subSequence(start, end).isBlank()) return
        val text = buildAnnotatedString {
            append(body.toString().substring(start, end))
            for (span in body.getSpans(start, end, CharacterStyle::class.java)) {
                val from = maxOf(start, body.getSpanStart(span)) - start
                val to = minOf(end, body.getSpanEnd(span)) - start
                if (from >= to) continue
                when (span) {
                    is StyleSpan -> addStyle(SpanStyle(
                        fontWeight = if (span.style and Typeface.BOLD != 0) FontWeight.Bold else null,
                        fontStyle = if (span.style and Typeface.ITALIC != 0) FontStyle.Italic else null), from, to)
                    is UnderlineSpan -> addStyle(SpanStyle(textDecoration = TextDecoration.Underline), from, to)
                    is URLSpan -> if (span.url.startsWith("https://")) {
                        addLink(LinkAnnotation.Url(span.url, TextLinkStyles(SpanStyle(color = linkColor,
                            textDecoration = TextDecoration.Underline))), from, to)
                    }
                }
            }
        }
        add(Block.Paragraph(text))
    }
    var offset = 0
    body.getSpans(0, body.length, ImageSpan::class.java).sortedBy { body.getSpanStart(it) }.forEach {
        paragraph(offset, body.getSpanStart(it))
        it.source?.takeIf { url -> url.startsWith("https://") }?.let { url -> add(Block.Image(url)) }
        offset = body.getSpanEnd(it)
    }
    paragraph(offset, body.length)
}

@Composable
internal fun ReaderScreen(code: String, model: ChannelsViewModel) {
    val repo = model.repo
    val article by remember(code) { repo.article(code) }.observeData(null)
    val comments by remember(code) { repo.articleComments(code) }.observeData(emptyList())
    val retry: () -> Unit = { model.runAction { repo.refreshArticle(code, force = true) } }
    LaunchedEffect(code) { model.runAction { repo.refreshArticle(code) } }
    val detail = article ?: return EmptyState(retry = retry)
    val summary = detail.summary
    val linkColor = MaterialTheme.colorScheme.primary
    val blocks by produceState(emptyList<Block>(), detail.htmlContent, linkColor) {
        value = withContext(Dispatchers.Default) {
            try {
                parseArticle(detail.htmlContent, linkColor)
            } catch (_: RuntimeException) {
                model.failed.value = true
                listOf(Block.Paragraph(AnnotatedString(summary.excerpt.orEmpty())))
            }
        }
    }
    var draft by rememberSaveable(code) { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize().wrapContentWidth().widthIn(max = 760.dp).fillMaxWidth().imePadding(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Text(summary.title, style = MaterialTheme.typography.headlineSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (summary.isMemberOnly) BadgePill(false)
                summary.siteName?.let { Text(it) }
                IconButton(haptic { model.bookmark(summary) }) {
                    Icon(if (summary.isBookmarked) ImageVector.vectorResource(R.drawable.ic_bookmark) else ImageVector.vectorResource(R.drawable.ic_bookmarkborder),
                        stringResource(if (summary.isBookmarked) R.string.remove_bookmark else R.string.bookmark))
                }
            }
        }
        items(blocks) {
            when (it) {
                is Block.Image -> AsyncImage(it.url, null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                is Block.Paragraph -> Text(it.text, style = MaterialTheme.typography.bodyLarge)
            }
        }
        item {
            HorizontalDivider()
            Heading(R.string.comments)
            if (detail.allowComments) {
                OutlinedTextField(draft, { draft = it }, Modifier.fillMaxWidth(), enabled = !sending,
                    label = { Text(stringResource(R.string.comments)) }, maxLines = 6)
                Button(enabled = draft.isNotBlank() && !sending, onClick = {
                    sending = true
                    model.runAction {
                        try {
                            repo.postArticleComment(code, draft.trim())
                            draft = ""
                        } finally { sending = false }
                    }
                }) { Text(stringResource(R.string.send)) }
            }
        }
        items(comments, key = { it.id }) {
            Column {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(it.authorName, style = MaterialTheme.typography.titleSmall)
                    Text(it.createdAt, style = MaterialTheme.typography.labelSmall)
                    if (it.isPending) Icon(ImageVector.vectorResource(R.drawable.ic_schedule), stringResource(R.string.pending))
                }
                Text(it.body)
            }
        }
    }
}
