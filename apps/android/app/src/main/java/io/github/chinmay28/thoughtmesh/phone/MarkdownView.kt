package io.github.chinmay28.thoughtmesh.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chinmay28.thoughtmesh.core.mesh.Markdown
import io.github.chinmay28.thoughtmesh.core.mesh.Markdown.Block
import io.github.chinmay28.thoughtmesh.core.mesh.Markdown.Inline

/**
 * Draws [Markdown.parse]'s tree — the web's `.md` styles in Compose. A
 * wikilink to a note that exists is the accent with a solid rule under it; one
 * to a note not written yet is fainter with a dashed rule, and opens the
 * create form, as on the web.
 */
class WikiActions(
    /** The path a target resolves to, or null. */
    val resolve: (String) -> String?,
    val open: (String) -> Unit,
    val create: (String) -> Unit,
)

private data class Rule(val start: Int, val end: Int, val dashed: Boolean)

@Composable
fun MarkdownView(src: String, wiki: WikiActions, modifier: Modifier = Modifier) {
    val blocks = remember(src) { Markdown.parse(src) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Blocks(blocks, wiki)
    }
}

@Composable
private fun Blocks(blocks: List<Block>, wiki: WikiActions) {
    val t = LocalTokens.current
    for (b in blocks) {
        when (b) {
            is Block.Heading -> RichText(
                b.inlines.let { listOf(it) }, wiki,
                TextStyle(fontSize = listOf(26, 21, 18, 16, 15, 14)[b.level - 1].sp, fontWeight = FontWeight.Bold, color = t.text),
                Modifier.padding(top = if (b.level <= 2) 6.dp else 2.dp),
            )

            is Block.Paragraph -> RichText(b.lines, wiki, TextStyle(fontSize = 16.sp, lineHeight = 24.sp, color = t.text))

            is Block.CodeBlock -> Box(
                Modifier.fillMaxWidth().clip(Radius).background(t.codeBg).horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 11.dp),
            ) { Text(b.text, fontFamily = Mono, fontSize = 13.sp, color = t.text) }

            is Block.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
                Box(Modifier.width(3.dp).fillMaxHeight().clip(Radius).background(t.border))
                Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalTokens provides t.copy(text = t.muted),
                    ) { Blocks(b.blocks, wiki) }
                }
            }

            is Block.ListBlock -> ListView(b, wiki)

            Block.Rule -> HorizontalDivider(color = t.border, modifier = Modifier.padding(vertical = 6.dp))
        }
    }
}

@Composable
private fun ListView(list: Block.ListBlock, wiki: WikiActions) {
    val t = LocalTokens.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        list.items.forEachIndexed { i, item ->
            Row {
                val marker = when {
                    item.task == true -> "☑"
                    item.task == false -> "☐"
                    list.ordered -> "${i + 1}."
                    else -> "•"
                }
                Text(marker, color = if (item.task != null) t.primary else t.muted, fontSize = 16.sp, modifier = Modifier.width(26.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RichText(
                        listOf(item.inlines), wiki,
                        TextStyle(
                            fontSize = 16.sp, lineHeight = 24.sp, color = if (item.task == true) t.muted else t.text,
                            textDecoration = if (item.task == true) TextDecoration.LineThrough else null,
                        ),
                    )
                    item.children?.let { ListView(it, wiki) }
                }
            }
        }
    }
}

/** Lines of inline markup, one line break between each — the note-taking convention. */
@Composable
private fun RichText(lines: List<List<Inline>>, wiki: WikiActions, style: TextStyle, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    val uri = LocalUriHandler.current
    val rules = ArrayList<Rule>()
    val text = buildAnnotatedString {
        fun add(items: List<Inline>) {
            for (x in items) when (x) {
                is Inline.Text -> append(x.text)
                is Inline.Code -> withStyle(SpanStyle(fontFamily = Mono, fontSize = 14.sp, background = t.codeBg)) { append(x.text) }
                is Inline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { add(x.children) }
                is Inline.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { add(x.children) }
                is Inline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { add(x.children) }
                is Inline.Image -> withStyle(SpanStyle(color = t.muted)) { append("[${x.alt.ifEmpty { "image" }}]") }
                is Inline.Link -> withLink(
                    LinkAnnotation.Clickable("url", TextLinkStyles(SpanStyle(color = t.primary, textDecoration = TextDecoration.Underline))) {
                        runCatching { uri.openUri(x.url) }
                    },
                ) { add(x.children) }

                is Inline.Wiki -> {
                    if (x.target.isEmpty()) {
                        append(x.label)
                    } else {
                        val path = wiki.resolve(x.target)
                        val start = length
                        withLink(
                            LinkAnnotation.Clickable(
                                "wiki",
                                TextLinkStyles(SpanStyle(color = if (path != null) t.primary else t.primary.copy(alpha = 0.75f), fontWeight = FontWeight.Medium)),
                            ) { if (path != null) wiki.open(path) else wiki.create(x.target) },
                        ) { append(x.label) }
                        rules += Rule(start, length, dashed = path == null)
                    }
                }
            }
        }
        lines.forEachIndexed { i, l ->
            if (i > 0) append("\n")
            add(l)
        }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val ruleColor = t.primary.copy(alpha = 0.5f)
    BasicText(
        text = text,
        style = style,
        onTextLayout = { layout = it },
        modifier = modifier.drawBehind {
            val l = layout ?: return@drawBehind
            for (r in rules) underline(l, r) { a, b, dashed ->
                drawLine(
                    ruleColor, a, b, strokeWidth = 1.dp.toPx(),
                    pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())) else null,
                )
            }
        },
    )
}

/** The web's `border-bottom` under a wikilink, line by line where it wraps. */
private inline fun underline(l: TextLayoutResult, r: Rule, draw: (Offset, Offset, Boolean) -> Unit) {
    if (r.end <= r.start || r.end > l.layoutInput.text.length) return
    val first = l.getLineForOffset(r.start)
    val last = l.getLineForOffset(r.end - 1)
    for (line in first..last) {
        val s = if (line == first) r.start else l.getLineStart(line)
        val e = if (line == last) r.end else l.getLineEnd(line, visibleEnd = true)
        val x1 = l.getHorizontalPosition(s, usePrimaryDirection = true)
        val x2 = if (line == last) l.getHorizontalPosition(e, usePrimaryDirection = true) else l.getLineRight(line)
        val y = l.getLineBottom(line) - 1f
        draw(Offset(minOf(x1, x2), y), Offset(maxOf(x1, x2), y), r.dashed)
    }
}
