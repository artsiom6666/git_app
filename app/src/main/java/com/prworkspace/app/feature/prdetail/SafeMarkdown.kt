package com.prworkspace.app.feature.prdetail

import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import org.commonmark.parser.Parser
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text as MdText
import org.commonmark.node.ThematicBreak

/**
 * Safe Markdown: CommonMark AST -> Compose Text blocks. No WebView, no HTML/JavaScript execution,
 * raw HTML tags ignored, and external links always require user confirmation before opening.
 */
data class MarkdownSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val linkUrl: String? = null,
)

sealed interface MarkdownBlock {
    data class ParagraphBlock(val spans: List<MarkdownSpan>) : MarkdownBlock
    data class HeadingBlock(val level: Int, val spans: List<MarkdownSpan>) : MarkdownBlock
    data class ListItemBlock(val marker: String, val depth: Int, val spans: List<MarkdownSpan>) : MarkdownBlock
    data class CodeBlock(val code: String) : MarkdownBlock
    data class QuoteBlock(val spans: List<MarkdownSpan>) : MarkdownBlock
    data object DividerBlock : MarkdownBlock
}

object SafeMarkdown {
    private const val MAX_MARKDOWN_INPUT = 200_000

    fun isSafeExternalLink(url: String?): Boolean {
        if (url.isNullOrBlank() || url.length > 2048) return false
        val trimmed = url.trim()
        if (!(trimmed.startsWith("https://", true) || trimmed.startsWith("http://", true))) return false
        return try {
            val uri = java.net.URI(trimmed)
            !uri.scheme.isNullOrBlank() && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    fun parseBlocks(markdown: String): List<MarkdownBlock> {
        val cleanInput = markdown.take(MAX_MARKDOWN_INPUT).replace('\u0000', ' ')
        val parser = Parser.builder().build()
        val doc = try {
            parser.parse(cleanInput)
        } catch (_: Exception) {
            return listOf(MarkdownBlock.ParagraphBlock(listOf(MarkdownSpan(cleanInput))))
        }
        val out = ArrayList<MarkdownBlock>()
        walkTopLevel(doc, out, listDepth = 0)
        return out
    }

    private fun walkTopLevel(parent: Node, out: MutableList<MarkdownBlock>, listDepth: Int) {
        var child = parent.firstChild
        var orderedIndex = 1
        var orderedStart = 1
        if (parent is OrderedList) orderedStart = parent.markerStartNumber
        while (child != null) {
            when (child) {
                is Paragraph -> {
                    val spans = collectInlineSpans(child)
                    if (spans.isNotEmpty()) out.add(MarkdownBlock.ParagraphBlock(spans))
                }
                is Heading -> {
                    val spans = collectInlineSpans(child)
                    out.add(MarkdownBlock.HeadingBlock(child.level.coerceIn(1, 6), spans))
                }
                is FencedCodeBlock -> {
                    out.add(MarkdownBlock.CodeBlock(child.literal.take(20_000)))
                }
                is IndentedCodeBlock -> {
                    out.add(MarkdownBlock.CodeBlock(child.literal.take(20_000)))
                }
                is BlockQuote -> {
                    // Collect quote's inline text safely.
                    val spans = collectInlineSpans(child)
                    out.add(MarkdownBlock.QuoteBlock(spans))
                    walkTopLevel(child, out, listDepth) // nested lists inside quote also shown cleanly
                }
                is BulletList -> {
                    orderedIndex = 1
                    walkListItems(child, out, listDepth + 1, ordered = false, startNumber = 1)
                }
                is OrderedList -> {
                    walkListItems(child, out, listDepth + 1, ordered = true, startNumber = child.markerStartNumber)
                }
                is ThematicBreak -> out.add(MarkdownBlock.DividerBlock)
                is ListItem -> {
                    out.add(MarkdownBlock.ListItemBlock("•", listDepth, collectInlineSpans(child)))
                }
                is HtmlBlock -> {
                    // Raw HTML ignored by design — never executed or rendered as HTML.
                    val literal = child.literal?.trim().orEmpty()
                    if (literal.isNotEmpty() && !literal.startsWith("<")) {
                        out.add(MarkdownBlock.ParagraphBlock(listOf(MarkdownSpan(literal))))
                    }
                }
                else -> {
                    // Fallback for custom container nodes: recurse into children for text.
                    walkTopLevel(child, out, listDepth)
                }
            }
            child = child.next
        }
    }

    private fun walkListItems(list: Node, out: MutableList<MarkdownBlock>, depth: Int, ordered: Boolean, startNumber: Int) {
        var itemNode = list.firstChild
        var number = startNumber
        while (itemNode != null) {
            if (itemNode is ListItem) {
                val itemSpan = collectInlineSpans(itemNode)
                val marker = if (ordered) "$number." else "•"
                if (itemSpan.isNotEmpty()) {
                    out.add(MarkdownBlock.ListItemBlock(marker, depth, itemSpan))
                }
                // Recurse into nested bullet lists inside item.
                var sub = itemNode.firstChild
                while (sub != null) {
                    if (sub is BulletList) walkListItems(sub, out, depth + 1, ordered = false, startNumber = 1)
                    else if (sub is OrderedList) walkListItems(sub, out, depth + 1, ordered = true, startNumber = sub.markerStartNumber)
                    sub = sub.next
                }
            }
            number++
            itemNode = itemNode.next
        }
    }

    private fun collectInlineSpans(parent: Node): List<MarkdownSpan> = InlineSpanCollector().collect(parent)

    private class InlineSpanCollector {
        private val out = ArrayList<MarkdownSpan>()

        fun collect(root: Node): List<MarkdownSpan> {
            var c = root.firstChild
            while (c != null) {
                visit(c, false, false, false, null)
                c = c.next
            }
            return out
        }

        private fun visitChildren(n: Node, bold: Boolean, italic: Boolean, code: Boolean, linkUrl: String?) {
            var c = n.firstChild
            while (c != null) {
                visit(c, bold, italic, code, linkUrl)
                c = c.next
            }
        }

        private fun visit(node: Node, bold: Boolean, italic: Boolean, code: Boolean, linkUrl: String?) {
            when (node) {
                is MdText -> if (node.literal.isNotEmpty()) {
                    out.add(MarkdownSpan(node.literal, bold, italic, code, linkUrl))
                }
                is Code -> out.add(MarkdownSpan(node.literal, bold, italic, code = true, linkUrl = linkUrl))
                is SoftLineBreak, is HardLineBreak -> out.add(MarkdownSpan("\n", bold, italic, code, linkUrl))
                is Link -> {
                    val dest = node.destination?.trim()
                    val safe = if (SafeMarkdown.isSafeExternalLink(dest)) dest else null
                    visitChildren(node, bold, italic, code, safe)
                }
                is Image -> out.add(MarkdownSpan("[image]", bold, italic, false, null))
                is HtmlInline -> { /* raw HTML tags ignored — never executed */ }
                is StrongEmphasis -> visitChildren(node, true, italic, code, linkUrl)
                is Emphasis -> visitChildren(node, bold, true, code, linkUrl)
                else -> visitChildren(node, bold, italic, code, linkUrl)
            }
        }
    }
}

private val LocalOnExternalLinkClick = staticCompositionLocalOf<(String) -> Unit> { { _: String -> } }

@Suppress("DEPRECATION")
@Composable
fun SafeMarkdownView(markdown: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var pendingLink by remember { mutableStateOf<String?>(null) }
    val blocks = remember(markdown) { SafeMarkdown.parseBlocks(markdown) }
    val linkColor = MaterialTheme.colorScheme.primary
    val textColor = MaterialTheme.colorScheme.onSurface
    val codeBg = MaterialTheme.colorScheme.surfaceVariant

    CompositionLocalProvider(LocalOnExternalLinkClick provides { url -> pendingLink = url }) {
        Column(modifier = modifier) {
            blocks.forEach { block ->
                when (block) {
                    is MarkdownBlock.ParagraphBlock -> {
                        MarkdownRichText(block.spans, MaterialTheme.typography.bodyMedium, textColor, linkColor, codeBg)
                        Spacer(Modifier.height(6.dp))
                    }
                    is MarkdownBlock.HeadingBlock -> {
                        val style = when (block.level) {
                            1 -> MaterialTheme.typography.titleLarge
                            2 -> MaterialTheme.typography.titleMedium
                            else -> MaterialTheme.typography.titleSmall
                        }
                        Spacer(Modifier.height(4.dp))
                        MarkdownRichText(block.spans, style, textColor, linkColor, codeBg, defaultBold = true)
                        Spacer(Modifier.height(6.dp))
                    }
                    is MarkdownBlock.ListItemBlock -> {
                        MarkdownRichText(
                            spans = listOf(MarkdownSpan("  ".repeat((block.depth - 1).coerceAtLeast(0)) + block.marker + "  ")) + block.spans,
                            style = MaterialTheme.typography.bodyMedium,
                            textColor = textColor,
                            linkColor = linkColor,
                            codeBg = codeBg,
                        )
                        Spacer(Modifier.height(2.dp))
                    }
                    is MarkdownBlock.CodeBlock -> {
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                            Text(
                                text = block.code,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    is MarkdownBlock.QuoteBlock -> {
                        Row {
                            Surface(color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(3.dp).height(20.dp)) {}
                            Spacer(Modifier.width(8.dp))
                            MarkdownRichText(block.spans, MaterialTheme.typography.bodyMedium, textColor, linkColor, codeBg, defaultItalic = true)
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    MarkdownBlock.DividerBlock -> {
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    }
                }
            }
        }
    }

    pendingLink?.let { url ->
        AlertDialog(
            onDismissRequest = { pendingLink = null },
            title = { Text("Open external link?") },
            text = {
                Text("This will open an external URL in your browser. Only continue if you trust this destination:\n\n$url")
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingLink = null
                    if (SafeMarkdown.isSafeExternalLink(url)) {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
                        } catch (_: Exception) {
                        }
                    }
                }) { Text("Open in browser") }
            },
            dismissButton = {
                TextButton(onClick = { pendingLink = null }) { Text("Cancel") }
            },
        )
    }
}

@Suppress("DEPRECATION")
@Composable
private fun MarkdownRichText(
    spans: List<MarkdownSpan>,
    style: androidx.compose.ui.text.TextStyle,
    textColor: androidx.compose.ui.graphics.Color,
    linkColor: androidx.compose.ui.graphics.Color,
    codeBg: androidx.compose.ui.graphics.Color,
    defaultBold: Boolean = false,
    defaultItalic: Boolean = false,
) {
    val onLinkClick = LocalOnExternalLinkClick.current
    val annotated: AnnotatedString = buildAnnotatedString {
        for (span in spans) {
            val start = length
            append(span.text)
            val end = length
            val weight = if (span.bold || defaultBold) FontWeight.Bold else FontWeight.Normal
            val italicStyle = if (span.italic || defaultItalic) FontStyle.Italic else FontStyle.Normal
            if (span.linkUrl != null && SafeMarkdown.isSafeExternalLink(span.linkUrl)) {
                addStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline, fontWeight = weight, fontStyle = italicStyle, fontFamily = if (span.code) FontFamily.Monospace else FontFamily.Default), start, end)
                addStringAnnotation(tag = "md_url", annotation = span.linkUrl, start = start, end = end)
            } else {
                addStyle(
                    SpanStyle(
                        color = textColor,
                        fontWeight = weight,
                        fontStyle = italicStyle,
                        fontFamily = if (span.code) FontFamily.Monospace else FontFamily.Default,
                        background = if (span.code) codeBg else androidx.compose.ui.graphics.Color.Transparent,
                    ),
                    start,
                    end,
                )
            }
        }
    }

    ClickableText(
        text = annotated,
        style = style.copy(color = textColor),
        onClick = { offset ->
            val annotations = annotated.getStringAnnotations(tag = "md_url", start = offset, end = offset)
            val url = annotations.firstOrNull()?.item
            if (url != null) onLinkClick(url)
        },
    )
}
