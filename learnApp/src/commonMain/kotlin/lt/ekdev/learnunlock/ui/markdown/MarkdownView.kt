package lt.ekdev.learnunlock.ui.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import lt.ekdev.learnunlock.domain.markdown.MdBlock
import lt.ekdev.learnunlock.domain.markdown.MdInline
import lt.ekdev.learnunlock.domain.markdown.isOpenableLink
import lt.ekdev.learnunlock.domain.markdown.links
import lt.ekdev.learnunlock.domain.markdown.plainText
import lt.ekdev.learnunlock.domain.markdown.visibleTarget
import lt.ekdev.learnunlock.text.Strings

private const val BULLET = "•"
private val MIN_COLUMN = 96.dp
private val MAX_COLUMN = 240.dp
private val CHAR_WIDTH = 8.dp // rough width of one bodyMedium character, for column widths

/**
 * Adds [blocks] to a lazy list: one item per block and, under each block with links, one
 * full-width button per link labelled with its real target (FR-18). Only openable links
 * have a button, and it opens the browser; nothing is loaded from the network here.
 */
fun LazyListScope.markdownItems(blocks: List<MdBlock>) {
    for (block in blocks) {
        item(contentType = "md-block") { MarkdownBlock(block) }
        for (link in block.links()) {
            item(contentType = "md-link") { LinkTarget(link) }
        }
    }
}

@Composable
private fun MarkdownBlock(block: MdBlock) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    when (block) {
        is MdBlock.Heading -> Text(
            text = inlineText(block.content),
            style = when (block.level) {
                1 -> typography.titleLarge
                2 -> typography.titleMedium
                else -> typography.titleSmall
            },
            color = colors.onBackground,
            modifier = Modifier.padding(top = 8.dp),
        )
        is MdBlock.Paragraph -> Text(
            text = inlineText(block.content),
            style = typography.bodyLarge,
            color = colors.onBackground,
        )
        is MdBlock.CodeBlock -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.surfaceVariant, RoundedCornerShape(8.dp))
                .horizontalScroll(rememberScrollState())
                .padding(12.dp),
        ) {
            Text(
                text = block.text,
                style = typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                color = colors.onSurfaceVariant,
                softWrap = false,
            )
        }
        is MdBlock.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (item in block.items) {
                val marker = if (item.ordered) item.number.toString() + "." else BULLET
                Row(modifier = Modifier.padding(start = (item.depth * 16).dp)) {
                    Text(
                        text = marker,
                        style = typography.bodyLarge,
                        color = colors.onBackground,
                        modifier = Modifier.width(28.dp),
                    )
                    Text(text = inlineText(item.content), style = typography.bodyLarge, color = colors.onBackground)
                }
            }
        }
        is MdBlock.Quote -> Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(colors.primary),
            )
            Text(
                text = inlineText(block.content),
                style = typography.bodyLarge,
                fontStyle = FontStyle.Italic,
                color = colors.onBackground,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
        MdBlock.ThematicBreak -> HorizontalDivider(color = colors.outlineVariant)
        is MdBlock.Table -> MarkdownTable(block)
    }
}

@Composable
private fun MarkdownTable(table: MdBlock.Table) {
    val colors = MaterialTheme.colorScheme
    // One fixed width per column from its longest cell, so rows line up inside the scroll.
    val widths: List<Dp> = table.header.indices.map { column ->
        val longest = (listOf(table.header[column]) + table.rows.map { it[column] }).maxOf { it.plainText().length }
        (CHAR_WIDTH * longest + 16.dp).coerceIn(MIN_COLUMN, MAX_COLUMN)
    }
    val total = widths.fold(0.dp) { sum, w -> sum + w }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    ) {
        TableRow(table.header, widths, bold = true)
        HorizontalDivider(modifier = Modifier.width(total), color = colors.outline)
        for (row in table.rows) {
            TableRow(row, widths, bold = false)
            HorizontalDivider(modifier = Modifier.width(total), color = colors.outlineVariant)
        }
    }
}

@Composable
private fun TableRow(cells: List<List<MdInline>>, widths: List<Dp>, bold: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row {
        cells.forEachIndexed { index, cell ->
            Text(
                text = inlineText(cell),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (bold) FontWeight.Bold else null,
                color = colors.onBackground,
                modifier = Modifier
                    .width(widths[index])
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun LinkTarget(link: MdInline.Link) = LinkTargetButton(link.target)

/**
 * [target] shown as itself ([visibleTarget]); a full-width 48 dp button that opens the
 * browser when [isOpenableLink], plain text otherwise (FR-18).
 */
@Composable
fun LinkTargetButton(target: String, modifier: Modifier = Modifier) {
    val label = visibleTarget(target)
    if (isOpenableLink(target)) {
        val uriHandler = LocalUriHandler.current
        OutlinedButton(
            onClick = {
                // No browser or a refused intent: nothing to do, and no exception text is shown.
                try {
                    uriHandler.openUri(target)
                } catch (e: Exception) {
                    Unit
                }
            },
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text(text = label, style = MaterialTheme.typography.bodySmall)
        }
    } else {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier,
        )
    }
}

@Composable
private fun inlineText(inlines: List<MdInline>): AnnotatedString {
    val colors = MaterialTheme.colorScheme
    return buildAnnotatedString { appendInlines(inlines, colors.surfaceVariant, colors.primary) }
}

private fun AnnotatedString.Builder.appendInlines(inlines: List<MdInline>, codeBackground: Color, linkColor: Color) {
    for (inline in inlines) {
        when (inline) {
            is MdInline.Text -> append(inline.text)
            is MdInline.Strong -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                appendInlines(inline.children, codeBackground, linkColor)
            }
            is MdInline.Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                appendInlines(inline.children, codeBackground, linkColor)
            }
            is MdInline.Code -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground)) {
                append(inline.text)
            }
            // Underlined but not clickable: the button under the block opens it (48 dp target).
            is MdInline.Link -> withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) {
                appendInlines(inline.children, codeBackground, linkColor)
            }
            is MdInline.Image -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                append("[")
                append(Strings.markdownImageNotLoaded)
                append(" ")
                append(inline.alt)
                append(" - ")
                append(visibleTarget(inline.target))
                append("]")
            }
        }
    }
}
