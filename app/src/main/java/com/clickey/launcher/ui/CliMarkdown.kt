package com.clickey.launcher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private sealed interface CliMdBlock {
    data class Heading(val level: Int, val text: String) : CliMdBlock
    data class Paragraph(val text: String) : CliMdBlock
    data class ListItem(val marker: String, val text: String, val indent: Int) : CliMdBlock
    data class Quote(val text: String) : CliMdBlock
    data class Code(val code: String) : CliMdBlock
    data object Divider : CliMdBlock
}

private val headingRegex = Regex("^(#{1,6})\\s+(.*)$")
private val dividerRegex = Regex("^(?:-{3,}|\\*{3,}|_{3,})\\s*$")
private val listRegex = Regex("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)$")

private fun parseCliMarkdown(source: String): List<CliMdBlock> {
    val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val blocks = mutableListOf<CliMdBlock>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            trimmed.startsWith("```") -> {
                val codeLines = mutableListOf<String>()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    codeLines.add(lines[i])
                    i++
                }
                if (i < lines.size) i++
                blocks.add(CliMdBlock.Code(codeLines.joinToString("\n").trimEnd('\n')))
            }
            trimmed.isEmpty() -> i++
            dividerRegex.matches(trimmed) -> {
                blocks.add(CliMdBlock.Divider)
                i++
            }
            headingRegex.matches(trimmed) -> {
                val match = headingRegex.matchEntire(trimmed)!!
                blocks.add(CliMdBlock.Heading(match.groupValues[1].length, match.groupValues[2].trim().trimEnd('#').trim()))
                i++
            }
            trimmed.startsWith(">") -> {
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                    quoteLines.add(lines[i].trimStart().removePrefix(">").trimStart())
                    i++
                }
                blocks.add(CliMdBlock.Quote(quoteLines.joinToString("\n")))
            }
            listRegex.matches(line) -> {
                val match = listRegex.matchEntire(line)!!
                val leading = match.groupValues[1].length
                val rawMarker = match.groupValues[2]
                val marker = if (rawMarker in listOf("-", "*", "+")) "•" else rawMarker
                blocks.add(CliMdBlock.ListItem(marker, match.groupValues[3], leading / 2))
                i++
            }
            else -> {
                val paragraphLines = mutableListOf<String>()
                while (i < lines.size) {
                    val current = lines[i]
                    val currentTrimmed = current.trim()
                    if (currentTrimmed.isEmpty() || currentTrimmed.startsWith("```") ||
                        dividerRegex.matches(currentTrimmed) || headingRegex.matches(currentTrimmed) ||
                        current.trimStart().startsWith(">") || listRegex.matches(current)
                    ) {
                        break
                    }
                    paragraphLines.add(current.trimEnd())
                    i++
                }
                blocks.add(CliMdBlock.Paragraph(paragraphLines.joinToString("\n")))
            }
        }
    }
    return blocks
}

private fun findClosingMarker(text: String, marker: String, from: Int): Int {
    var j = from
    while (j <= text.length - marker.length) {
        if (text.startsWith(marker, j) && (j == 0 || text[j - 1] != '\\')) return j
        j++
    }
    return -1
}

private fun AnnotatedString.Builder.appendStyled(text: String, style: SpanStyle) {
    if (text.isEmpty()) return
    val start = length
    append(text)
    addStyle(style, start, length)
}

private fun appendInlineMarkdown(
    out: AnnotatedString.Builder,
    text: String,
    style: SpanStyle,
    codeBg: Color,
    codeColor: Color,
    linkColor: Color,
    mutedColor: Color
) {
    var i = 0
    val n = text.length
    while (i < n) {
        val c = text[i]
        if (c == '\\' && i + 1 < n && text[i + 1] in "\\`*_{}[]()#+-.!~|>") {
            out.appendStyled(text[i + 1].toString(), style)
            i += 2
            continue
        }
        if (c == '`') {
            var ticks = 1
            while (i + ticks < n && text[i + ticks] == '`') ticks++
            val fence = "`".repeat(ticks)
            val end = text.indexOf(fence, i + ticks)
            if (end >= 0) {
                val content = text.substring(i + ticks, end)
                out.appendStyled(content, style.merge(SpanStyle(background = codeBg, color = codeColor)))
                i = end + ticks
                continue
            }
        }
        val triple = when {
            text.startsWith("***", i) -> "***"
            text.startsWith("___", i) -> "___"
            else -> null
        }
        if (triple != null) {
            val end = findClosingMarker(text, triple, i + 3)
            if (end > 0) {
                appendInlineMarkdown(
                    out,
                    text.substring(i + 3, end),
                    style.merge(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)),
                    codeBg, codeColor, linkColor, mutedColor
                )
                i = end + 3
                continue
            }
        }
        val double = when {
            text.startsWith("**", i) -> "**"
            text.startsWith("__", i) -> "__"
            else -> null
        }
        if (double != null) {
            val end = findClosingMarker(text, double, i + 2)
            if (end > 0) {
                appendInlineMarkdown(
                    out,
                    text.substring(i + 2, end),
                    style.merge(SpanStyle(fontWeight = FontWeight.Bold)),
                    codeBg, codeColor, linkColor, mutedColor
                )
                i = end + 2
                continue
            }
        }
        if (text.startsWith("~~", i)) {
            val end = findClosingMarker(text, "~~", i + 2)
            if (end > 0) {
                appendInlineMarkdown(
                    out,
                    text.substring(i + 2, end),
                    style.merge(SpanStyle(textDecoration = TextDecoration.LineThrough)),
                    codeBg, codeColor, linkColor, mutedColor
                )
                i = end + 2
                continue
            }
        }
        if (c == '*' || c == '_') {
            val prevOk = c != '_' || i == 0 || !text[i - 1].isLetterOrDigit()
            val nextOk = i + 1 < n && !text[i + 1].isWhitespace()
            if (prevOk && nextOk) {
                val marker = c.toString()
                val end = findClosingMarker(text, marker, i + 1)
                if (end > 0 && !text[end - 1].isWhitespace()) {
                    appendInlineMarkdown(
                        out,
                        text.substring(i + 1, end),
                        style.merge(SpanStyle(fontStyle = FontStyle.Italic)),
                        codeBg, codeColor, linkColor, mutedColor
                    )
                    i = end + 1
                    continue
                }
            }
        }
        if (c == '[') {
            val closeBracket = text.indexOf(']', i + 1)
            if (closeBracket > i && closeBracket + 1 < n && text[closeBracket + 1] == '(') {
                val closeParen = text.indexOf(')', closeBracket + 2)
                if (closeParen > closeBracket) {
                    val label = text.substring(i + 1, closeBracket)
                    val url = text.substring(closeBracket + 2, closeParen).trim()
                    appendInlineMarkdown(
                        out,
                        label.ifBlank { url },
                        style.merge(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                        codeBg, codeColor, linkColor, mutedColor
                    )
                    if (label.isNotBlank() && url.isNotBlank() && url != label) {
                        out.appendStyled(" ($url)", style.merge(SpanStyle(color = mutedColor)))
                    }
                    i = closeParen + 1
                    continue
                }
            }
        }
        out.appendStyled(c.toString(), style)
        i++
    }
}

private fun buildInlineMarkdown(
    text: String,
    baseStyle: SpanStyle,
    codeBg: Color,
    codeColor: Color,
    linkColor: Color,
    mutedColor: Color
): AnnotatedString = buildAnnotatedString {
    appendInlineMarkdown(this, text, baseStyle, codeBg, codeColor, linkColor, mutedColor)
}

@Composable
fun CliMarkdownText(
    text: String,
    modifier: Modifier = Modifier
) {
    val blocks = remember(text) { parseCliMarkdown(text) }
    val baseColor = MaterialTheme.colorScheme.onBackground
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val codeBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    val codeColor = baseColor
    val linkColor = baseColor
    val bodyStyle = TextStyle(
        fontFamily = JetBrainsMono,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = (-0.35).sp,
        color = baseColor
    )
    val baseSpan = SpanStyle(color = baseColor)
    val quoteBarColor = MaterialTheme.colorScheme.outline

    Column(modifier = modifier) {
        blocks.forEach { block ->
            when (block) {
                is CliMdBlock.Heading -> {
                    val size = when (block.level) {
                        1 -> 14.5.sp
                        2 -> 13.5.sp
                        3 -> 12.5.sp
                        else -> 11.5.sp
                    }
                    Text(
                        text = buildInlineMarkdown(
                            block.text,
                            baseSpan.merge(SpanStyle(fontWeight = FontWeight.Bold)),
                            codeBg, codeColor, linkColor, mutedColor
                        ),
                        style = TextStyle(
                            fontFamily = JetBrainsMono,
                            fontSize = size,
                            lineHeight = (size.value * 1.4f).sp,
                            letterSpacing = (-0.3).sp,
                            fontWeight = FontWeight.Bold,
                            color = baseColor
                        ),
                        modifier = Modifier.padding(top = 3.dp, bottom = 2.dp)
                    )
                }
                is CliMdBlock.Paragraph -> {
                    Text(
                        text = buildInlineMarkdown(block.text, baseSpan, codeBg, codeColor, linkColor, mutedColor),
                        style = bodyStyle,
                        modifier = Modifier.padding(vertical = 1.dp)
                    )
                }
                is CliMdBlock.ListItem -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (block.indent * 12).dp, top = 0.5.dp, bottom = 0.5.dp)
                    ) {
                        Text(
                            text = block.marker,
                            style = bodyStyle.copy(color = mutedColor),
                            modifier = Modifier.widthIn(min = 16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = buildInlineMarkdown(block.text, baseSpan, codeBg, codeColor, linkColor, mutedColor),
                            style = bodyStyle,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is CliMdBlock.Quote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                            .padding(vertical = 2.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(2.dp)
                                .fillMaxHeight()
                                .background(quoteBarColor)
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = buildInlineMarkdown(
                                block.text,
                                SpanStyle(color = mutedColor),
                                codeBg, codeColor, linkColor, mutedColor
                            ),
                            style = bodyStyle.copy(color = mutedColor),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is CliMdBlock.Code -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(codeBg)
                            .padding(horizontal = 7.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = block.code,
                            style = TextStyle(
                                fontFamily = JetBrainsMono,
                                fontSize = 10.5.sp,
                                lineHeight = 14.5.sp,
                                letterSpacing = (-0.3).sp,
                                color = baseColor
                            )
                        )
                    }
                }
                CliMdBlock.Divider -> {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                        thickness = 0.5.dp,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }
            }
        }
    }
}
