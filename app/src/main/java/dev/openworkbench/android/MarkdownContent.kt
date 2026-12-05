package dev.openworkbench.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import org.commonmark.node.*
import org.commonmark.parser.Parser
import java.net.URI

/**
 * Native CommonMark renderer: selectable Compose text, headings, lists, quotes and code.
 * HTML is inert literal text, images are labelled placeholders, and there is no WebView,
 * HTML execution, implicit browser launch or remote resource loading. Explicit valid HTTPS
 * links only reach the host callback. Relative/credential-bearing/other-scheme links stay text.
 * Input, tree traversal, nesting and code previews are bounded for untrusted repository data.
 */
@Composable
fun MarkdownContent(
    markdown: String,
    onOpenHttps: (String) -> Unit,
    modifier: Modifier = Modifier,
    maxCharacters: Int = 100_000,
) {
    val bound = maxCharacters.coerceIn(1, 200_000)
    val document = remember(markdown, bound) { parseMarkdown(markdown, bound) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (document.parseFailed) {
            Text("Markdown 解析不可用，以下为纯文本预览。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MarkdownBlocks(document.blocks, onOpenHttps)
            }
        }
        if (document.truncated) Text("为保持界面安全流畅，较长或过深内容已省略；此处并非完整文件。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (document.hasImages) Text("Markdown 图片不会自动联网加载。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private data class MarkdownDocumentUi(
    val blocks: List<MarkdownBlockUi>, val truncated: Boolean, val parseFailed: Boolean, val hasImages: Boolean,
)
private data class MarkdownSpanUi(
    val text: String, val bold: Boolean = false, val italic: Boolean = false,
    val code: Boolean = false, val httpsLink: String? = null,
)
private sealed interface MarkdownBlockUi {
    data class Paragraph(val spans: List<MarkdownSpanUi>, val heading: Int? = null) : MarkdownBlockUi
    data class CodeBlock(val text: String, val language: String = "") : MarkdownBlockUi
    data class Quote(val blocks: List<MarkdownBlockUi>) : MarkdownBlockUi
    data class ListEntry(val marker: String, val blocks: List<MarkdownBlockUi>) : MarkdownBlockUi
    data object Rule : MarkdownBlockUi
}

private class MarkdownBudget {
    var nodes = 1000
    var truncated = false
    var hasImages = false
    fun visit(depth: Int): Boolean {
        if (nodes <= 0 || depth > 16) { truncated = true; return false }
        nodes--
        return true
    }
}

internal data class NativeTextPreview(val text: String, val truncated: Boolean)

internal fun boundedNativeText(value: String, maxCharacters: Int = 30_000, maxLines: Int = 600): NativeTextPreview {
    var end = minOf(value.length, maxCharacters)
    var lines = 1
    for (index in 0 until end) {
        if (value[index] in "\n\r\u2028\u2029" && ++lines > maxLines) { end = index; break }
    }
    return NativeTextPreview(value.substring(0, end), end < value.length)
}

private val markdownParser: Parser = Parser.builder().build()

private fun parseMarkdown(source: String, bound: Int): MarkdownDocumentUi {
    val visible = source.take(bound)
    val budget = MarkdownBudget()
    budget.truncated = visible.length < source.length
    return try {
        val root = markdownParser.parse(visible)
        MarkdownDocumentUi(blocksFrom(root, budget, 0), budget.truncated, false, budget.hasImages)
    } catch (_: Exception) {
        plainMarkdownFallback(visible, budget.truncated)
    } catch (_: StackOverflowError) {
        // An adversarial parser input must degrade to inert text rather than crash this UI.
        plainMarkdownFallback(visible, true)
    }
}

private fun plainMarkdownFallback(visible: String, truncated: Boolean): MarkdownDocumentUi {
    val preview = boundedNativeText(visible)
    return MarkdownDocumentUi(listOf(MarkdownBlockUi.CodeBlock(preview.text)), truncated || preview.truncated, true, false)
}

private fun blocksFrom(parent: Node, budget: MarkdownBudget, depth: Int): List<MarkdownBlockUi> {
    val blocks = mutableListOf<MarkdownBlockUi>()
    var child = parent.firstChild
    while (child != null) {
        if (!budget.visit(depth)) break
        when (child) {
            is Heading -> blocks.add(MarkdownBlockUi.Paragraph(spansFrom(child, budget, depth + 1), child.level))
            is Paragraph -> blocks.add(MarkdownBlockUi.Paragraph(spansFrom(child, budget, depth + 1)))
            is FencedCodeBlock -> {
                val preview = boundedNativeText(child.literal)
                if (preview.truncated) budget.truncated = true
                blocks.add(MarkdownBlockUi.CodeBlock(preview.text, child.info.trim().substringBefore(' ').take(40)))
            }
            is IndentedCodeBlock -> {
                val preview = boundedNativeText(child.literal)
                if (preview.truncated) budget.truncated = true
                blocks.add(MarkdownBlockUi.CodeBlock(preview.text))
            }
            is HtmlBlock -> {
                val preview = boundedNativeText(child.literal)
                if (preview.truncated) budget.truncated = true
                blocks.add(MarkdownBlockUi.CodeBlock(preview.text, "HTML · 仅文本"))
            }
            is BlockQuote -> blocks.add(MarkdownBlockUi.Quote(blocksFrom(child, budget, depth + 1)))
            is BulletList -> blocks.addAll(listFrom(child, budget, depth + 1, null))
            is OrderedList -> blocks.addAll(listFrom(child, budget, depth + 1, child.startNumber))
            is ThematicBreak -> blocks.add(MarkdownBlockUi.Rule)
            else -> blocks.addAll(blocksFrom(child, budget, depth + 1))
        }
        child = child.next
    }
    return blocks
}

private fun listFrom(parent: Node, budget: MarkdownBudget, depth: Int, start: Int?): List<MarkdownBlockUi> {
    val entries = mutableListOf<MarkdownBlockUi>()
    var child = parent.firstChild
    var number = start ?: 0
    while (child != null) {
        if (!budget.visit(depth)) break
        val marker = if (start == null) "•" else "${number++}."
        entries.add(MarkdownBlockUi.ListEntry(marker, blocksFrom(child, budget, depth + 1)))
        child = child.next
    }
    return entries
}

private fun spansFrom(parent: Node, budget: MarkdownBudget, depth: Int, inherited: MarkdownSpanUi = MarkdownSpanUi("")): List<MarkdownSpanUi> {
    val spans = mutableListOf<MarkdownSpanUi>()
    var child = parent.firstChild
    while (child != null) {
        if (!budget.visit(depth)) break
        when (child) {
            is org.commonmark.node.Text -> spans.add(inherited.copy(text = child.literal))
            is Code -> spans.add(inherited.copy(text = child.literal, code = true))
            is SoftLineBreak -> spans.add(inherited.copy(text = " "))
            is HardLineBreak -> spans.add(inherited.copy(text = "\n"))
            is HtmlInline -> spans.add(inherited.copy(text = child.literal, code = true, httpsLink = null))
            is Emphasis -> spans.addAll(spansFrom(child, budget, depth + 1, inherited.copy(italic = true)))
            is StrongEmphasis -> spans.addAll(spansFrom(child, budget, depth + 1, inherited.copy(bold = true)))
            is Link -> spans.addAll(spansFrom(child, budget, depth + 1,
                inherited.copy(httpsLink = child.destination.takeIf(::markdownHttpsLink))))
            is Image -> {
                budget.hasImages = true
                val alt = imageAlt(child)
                spans.add(inherited.copy(text = "[图片${if (alt.isBlank()) "" else "：$alt"} · 未加载]", httpsLink = null))
            }
            else -> spans.addAll(spansFrom(child, budget, depth + 1, inherited))
        }
        child = child.next
    }
    var remainingCharacters = 10_000
    val bounded = mutableListOf<MarkdownSpanUi>()
    spans.forEach { span ->
        if (remainingCharacters > 0) {
            val text = span.text.take(remainingCharacters)
            bounded.add(span.copy(text = text))
            remainingCharacters -= text.length
            if (text.length < span.text.length) budget.truncated = true
        } else if (span.text.isNotEmpty()) budget.truncated = true
    }
    return bounded
}

/** Iterative alt extraction does not trust image URLs or recursively walk arbitrary depth. */
private fun imageAlt(image: Image): String {
    val result = StringBuilder()
    val queue = java.util.ArrayDeque<Node>()
    image.firstChild?.let(queue::addLast)
    var remaining = 64
    while (queue.isNotEmpty() && remaining-- > 0 && result.length < 200) {
        val node = queue.removeFirst()
        if (node is org.commonmark.node.Text) result.append(node.literal)
        if (node is Code) result.append(node.literal)
        node.next?.let(queue::addFirst)
        node.firstChild?.let(queue::addFirst)
    }
    return result.toString().take(200)
}

@Composable
private fun MarkdownBlocks(blocks: List<MarkdownBlockUi>, onOpenHttps: (String) -> Unit) {
    blocks.forEach { block ->
        when (block) {
            is MarkdownBlockUi.Paragraph -> MarkdownParagraph(block, onOpenHttps)
            is MarkdownBlockUi.CodeBlock -> {
                Surface(shape = UiDesign.shape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(UiDesign.medium), verticalArrangement = Arrangement.spacedBy(UiDesign.small)) {
                        if (block.language.isNotBlank()) Text(block.language, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(block.text, Modifier.fillMaxWidth(), maxLines = 600,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                    }
                }
            }
            is MarkdownBlockUi.Quote -> {
                Row(Modifier.fillMaxWidth()) {
                    Box(Modifier.width(3.dp).height(24.dp).background(MaterialTheme.colorScheme.primary))
                    Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        MarkdownBlocks(block.blocks, onOpenHttps)
                    }
                }
            }
            is MarkdownBlockUi.ListEntry -> {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(block.marker, style = MaterialTheme.typography.bodyMedium)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MarkdownBlocks(block.blocks, onOpenHttps)
                    }
                }
            }
            MarkdownBlockUi.Rule -> HorizontalDivider()
        }
    }
}

@Composable
private fun MarkdownParagraph(block: MarkdownBlockUi.Paragraph, onOpenHttps: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val text = buildAnnotatedString {
        block.spans.forEach { span ->
            val style = SpanStyle(
                fontWeight = if (span.bold) FontWeight.Bold else null,
                fontStyle = if (span.italic) FontStyle.Italic else null,
                fontFamily = if (span.code) FontFamily.Monospace else null,
                background = if (span.code) colors.surfaceContainerHighest else androidx.compose.ui.graphics.Color.Unspecified,
            )
            withStyle(style) {
                if (span.httpsLink != null) {
                    val destination = span.httpsLink
                    withLink(LinkAnnotation.Clickable(destination,
                        styles = TextLinkStyles(style = SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)),
                        linkInteractionListener = LinkInteractionListener { onOpenHttps(destination) })) {
                        append(span.text)
                    }
                } else append(span.text)
            }
        }
    }
    val style = when (block.heading) {
        1 -> MaterialTheme.typography.headlineSmall
        2 -> MaterialTheme.typography.titleLarge
        3 -> MaterialTheme.typography.titleMedium
        4, 5, 6 -> MaterialTheme.typography.titleSmall
        else -> MaterialTheme.typography.bodyMedium
    }
    Text(text, style = style, fontWeight = if (block.heading != null) FontWeight.Bold else null,
        maxLines = 600, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

private fun markdownHttpsLink(value: String): Boolean = try {
    val uri = URI(value)
    value.length <= 4096 && value.none { Character.isISOControl(it) } && uri.scheme.equals("https", true) &&
        !uri.host.isNullOrBlank() && uri.userInfo == null
} catch (_: Exception) { false }
