package lt.ekdev.learnunlock.domain.markdown

/**
 * Inline Markdown content. Nothing here is ever interpreted as HTML or loaded from the
 * network: raw HTML stays [Text], an [Image] is only its alt text and target (FR-18).
 */
sealed interface MdInline {
    data class Text(val text: String) : MdInline
    data class Strong(val children: List<MdInline>) : MdInline
    data class Emphasis(val children: List<MdInline>) : MdInline
    data class Code(val text: String) : MdInline

    /** [openable] is [isOpenableLink] of [target]; the UI shows [target] itself, never only the text. */
    data class Link(val children: List<MdInline>, val target: String, val openable: Boolean) : MdInline
    data class Image(val alt: String, val target: String) : MdInline
}

/** One list entry; [depth] 0..[MarkdownParser.MAX_LIST_DEPTH]; [number] is 0 for bullets. */
data class MdListItem(val depth: Int, val ordered: Boolean, val number: Int, val content: List<MdInline>)

sealed interface MdBlock {
    data class Heading(val level: Int, val content: List<MdInline>) : MdBlock
    data class Paragraph(val content: List<MdInline>) : MdBlock
    data class CodeBlock(val language: String?, val text: String) : MdBlock

    /** [ordered] and [start] describe the top-level items; nested items carry their own kind. */
    data class ListBlock(val ordered: Boolean, val start: Int, val items: List<MdListItem>) : MdBlock
    data class Quote(val content: List<MdInline>) : MdBlock
    data object ThematicBreak : MdBlock

    /** Every row has exactly as many cells as [header]. */
    data class Table(val header: List<List<MdInline>>, val rows: List<List<List<MdInline>>>) : MdBlock
}

/** Every link in this block, in reading order (images are not links). */
fun MdBlock.links(): List<MdInline.Link> {
    val out = ArrayList<MdInline.Link>()
    fun collect(inlines: List<MdInline>) {
        for (inline in inlines) {
            when (inline) {
                is MdInline.Link -> out += inline
                is MdInline.Strong -> collect(inline.children)
                is MdInline.Emphasis -> collect(inline.children)
                else -> Unit
            }
        }
    }
    inlineLists().forEach(::collect)
    return out
}

/** The inline runs of this block, in reading order. */
fun MdBlock.inlineLists(): List<List<MdInline>> = when (this) {
    is MdBlock.Heading -> listOf(content)
    is MdBlock.Paragraph -> listOf(content)
    is MdBlock.Quote -> listOf(content)
    is MdBlock.ListBlock -> items.map { it.content }
    is MdBlock.Table -> header + rows.flatten()
    is MdBlock.CodeBlock, MdBlock.ThematicBreak -> emptyList()
}

/** The text a reader sees, without markup (an image counts as its alt text). */
fun List<MdInline>.plainText(): String = buildString { appendPlain(this@plainText) }

private fun StringBuilder.appendPlain(inlines: List<MdInline>) {
    for (inline in inlines) {
        when (inline) {
            is MdInline.Text -> append(inline.text)
            is MdInline.Code -> append(inline.text)
            is MdInline.Strong -> appendPlain(inline.children)
            is MdInline.Emphasis -> appendPlain(inline.children)
            is MdInline.Link -> appendPlain(inline.children)
            is MdInline.Image -> append(inline.alt)
        }
    }
}

/**
 * Whether [target] may be opened in the browser: an `http`/`https` URL (scheme in any
 * case) with a non-empty ASCII host, no user info (`@`) or backslash in the authority,
 * and no whitespace or hidden character ([visibleTarget] would escape it), so the label
 * Edgar reads is the URL that opens (FR-18).
 */
fun isOpenableLink(target: String): Boolean = webHost(target) != null

/**
 * The lowercased host of [url] when [isOpenableLink] allows it (an IPv6 literal keeps its
 * brackets), else null. The one parser behind both the link rule and the hosts shown as
 * text (FR-18, FR-22), so a shown host is always the host that opens.
 */
fun webHost(url: String): String? {
    val rest = when {
        url.startsWith("https://", ignoreCase = true) -> url.substring(8)
        url.startsWith("http://", ignoreCase = true) -> url.substring(7)
        else -> return null
    }
    if (url.any { it.isWhitespace() || isHiddenChar(it) }) return null
    val authority = rest.takeWhile { it != '/' && it != '?' && it != '#' }
    if (authority.any { it == '@' || it == '\\' || it.code > 0x7F }) return null
    if (authority.substringBefore(':').isEmpty()) return null
    val host = if (authority.startsWith("[") && ']' in authority) {
        authority.substringBefore(']') + "]"
    } else {
        authority.substringBefore(':')
    }
    return host.lowercase()
}

/**
 * [target] as a label: every control, format (bidirectional, zero-width, tag), surrogate
 * (non-BMP) or Hangul-filler character is written as `\uXXXX`, so a label can never be
 * reordered or hide part of the URL.
 */
fun visibleTarget(target: String): String = buildString {
    for (c in target) {
        if (isHiddenChar(c)) append("\\u").append(c.code.toString(16).uppercase().padStart(4, '0')) else append(c)
    }
}

private fun isHiddenChar(c: Char): Boolean = c.isSurrogate() || isHiddenBmpChar(c)

/**
 * A Basic-Multilingual-Plane character that would hide or reorder text: every control (Cc)
 * and format (Cf) character, with the bidirectional, zero-width and other invisible format
 * characters also listed by code (Kotlin's category table may lag Unicode), and the Hangul
 * fillers. Shared by [visibleTarget] and `safePlainText`; surrogates are each caller's rule.
 */
internal fun isHiddenBmpChar(c: Char): Boolean {
    if (c.category == CharCategory.CONTROL || c.category == CharCategory.FORMAT) return true
    val code = c.code
    return code <= 0x1F || code in 0x7F..0x9F || code == 0x061C ||
        code in 0x200B..0x200F || code in 0x202A..0x202E || code in 0x2060..0x2064 || code in 0x2066..0x206F ||
        code == 0xFEFF || code in 0xFFF9..0xFFFB ||
        code == 0x115F || code == 0x1160 || code == 0x3164 || code == 0xFFA0 // Hangul fillers
}

/**
 * A line-based parser for the Markdown subset of the seed lessons and the news pipeline's
 * drafts (`add-session-screen` design §6). Linear time: no regular expressions, delimiter
 * matching scans forward once with stacks, and every forward search is bounded or
 * remembered. Unknown or unmatched syntax stays plain text.
 */
object MarkdownParser {
    /** Deepest list level (0-based). */
    const val MAX_LIST_DEPTH = 3

    /** Deepest nesting of emphasis and links; deeper content is kept as plain text. */
    const val MAX_NESTING = 16

    fun parse(md: String): List<MdBlock> = BlockParser(md).parse()

    fun parseInlines(text: String): List<MdInline> = InlineParser(text).parse()
}

// ---------------------------------------------------------------------------------------
// Blocks

private const val MAX_FENCE_RUN = 32 // longer backtick/tilde runs are text, not a fence
private const val MAX_BREAK_RUN = 200 // longer -/*/_ runs are text, not a thematic break
private const val MAX_TABLE_COLUMNS = 32 // a wider header row is a paragraph, not a table

private data class Fence(val char: Char, val run: Int, val indent: Int, val language: String?)

private class ListBuilder(val ordered: Boolean, val start: Int) {
    val items = ArrayList<MdListItem>()
    val lines = ArrayList<StringBuilder>()
    val indents = ArrayList<Int>()
    val lastAtDepth = arrayOfNulls<MdListItem>(MarkdownParser.MAX_LIST_DEPTH + 1)
    var blankSinceItem = false
}

private class ParsedItem(val indent: Int, val ordered: Boolean, val number: Int, val text: String)

private class BlockParser(md: String) {
    private val lines = md.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    private val blocks = ArrayList<MdBlock>()
    private val paragraph = ArrayList<String>()
    private val quote = ArrayList<String>()
    private var list: ListBuilder? = null

    fun parse(): List<MdBlock> {
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank()) {
                flushParagraph()
                flushQuote()
                list?.blankSinceItem = true
                i++
                continue
            }
            val fence = fenceOpen(line)
            if (fence != null) {
                flushAll()
                i = readFence(i + 1, fence)
                continue
            }
            val heading = heading(line)
            if (heading != null) {
                flushAll()
                blocks += heading
                i++
                continue
            }
            if (isBreak(line)) {
                flushAll()
                blocks += MdBlock.ThematicBreak
                i++
                continue
            }
            val quoted = quoteContent(line)
            if (quoted != null) {
                flushParagraph()
                flushList()
                quote += quoted
                i++
                continue
            }
            if (i + 1 < lines.size && isTableStart(line, lines[i + 1])) {
                flushAll()
                i = readTable(i)
                continue
            }
            val item = listItem(line)
            if (item != null) {
                flushParagraph()
                flushQuote()
                addItem(item)
                i++
                continue
            }
            flushQuote()
            val open = list
            if (open != null && !open.blankSinceItem) {
                open.lines.last().append(' ').append(line.trim())
                i++
                continue
            }
            flushList()
            paragraph += line.trim()
            i++
        }
        flushAll()
        return blocks
    }

    private fun flushAll() {
        flushParagraph()
        flushQuote()
        flushList()
    }

    private fun flushParagraph() {
        if (paragraph.isEmpty()) return
        blocks += MdBlock.Paragraph(MarkdownParser.parseInlines(paragraph.joinToString(" ")))
        paragraph.clear()
    }

    private fun flushQuote() {
        if (quote.isEmpty()) return
        val text = quote.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
        blocks += MdBlock.Quote(MarkdownParser.parseInlines(text))
        quote.clear()
    }

    private fun flushList() {
        val open = list ?: return
        val items = open.items.mapIndexed { index, item ->
            item.copy(content = MarkdownParser.parseInlines(open.lines[index].toString()))
        }
        blocks += MdBlock.ListBlock(open.ordered, open.start, items)
        list = null
    }

    private fun addItem(item: ParsedItem) {
        var open = list
        if (open != null) {
            val depth = depthIn(open, item.indent, peek = true)
            if (depth == 0 && item.ordered != open.ordered) {
                flushList()
                open = null
            }
        }
        if (open == null) {
            open = ListBuilder(item.ordered, if (item.ordered) item.number else 1)
            list = open
        }
        val depth = depthIn(open, item.indent, peek = false)
        for (d in depth + 1..MarkdownParser.MAX_LIST_DEPTH) open.lastAtDepth[d] = null
        val previous = open.lastAtDepth[depth]
        val number = when {
            !item.ordered -> 0
            previous != null && previous.ordered -> previous.number + 1
            else -> item.number
        }
        val stored = MdListItem(depth, item.ordered, number, emptyList())
        open.items += stored
        open.lines += StringBuilder(item.text)
        open.lastAtDepth[depth] = stored
        open.blankSinceItem = false
    }

    // Depth by indentation relative to the list's earlier items: 2+ more spaces nest one level.
    private fun depthIn(open: ListBuilder, indent: Int, peek: Boolean): Int {
        val indents = if (peek) ArrayList(open.indents) else open.indents
        while (indents.isNotEmpty() && indent < indents.last()) indents.removeAt(indents.lastIndex)
        if (indents.isEmpty()) {
            indents += indent
            return 0
        }
        if (indent - indents.last() >= 2 && indents.size <= MarkdownParser.MAX_LIST_DEPTH) indents += indent
        return indents.size - 1
    }

    private fun readFence(from: Int, fence: Fence): Int {
        val body = ArrayList<String>()
        var i = from
        while (i < lines.size) {
            val line = lines[i]
            if (isFenceClose(line, fence)) {
                i++
                break
            }
            body += stripIndent(line, fence.indent)
            i++
        }
        blocks += MdBlock.CodeBlock(fence.language, body.joinToString("\n"))
        return i
    }

    private fun readTable(from: Int): Int {
        val header = splitCells(lines[from])
        val width = header.size
        val rows = ArrayList<List<List<MdInline>>>()
        var i = from + 2
        while (i < lines.size && lines[i].isNotBlank() && lines[i].contains('|') && !startsOtherBlock(lines[i])) {
            val cells = splitCells(lines[i]).take(width)
            rows += (cells + List(width - cells.size) { "" }).map { MarkdownParser.parseInlines(it) }
            i++
        }
        blocks += MdBlock.Table(header.map { MarkdownParser.parseInlines(it) }, rows)
        return i
    }

    private fun startsOtherBlock(line: String): Boolean =
        fenceOpen(line) != null || heading(line) != null || isBreak(line) || quoteContent(line) != null
}

private fun leadingSpaces(line: String): Int {
    var n = 0
    for (c in line) {
        when (c) {
            ' ' -> n++
            '\t' -> n += 4
            else -> return n
        }
    }
    return n
}

private fun stripIndent(line: String, indent: Int): String {
    var i = 0
    while (i < line.length && i < indent && line[i] == ' ') i++
    return line.substring(i)
}

private fun fenceOpen(line: String): Fence? {
    val indent = leadingSpaces(line)
    if (indent > 3) return null
    val rest = line.trimStart()
    val c = rest.firstOrNull() ?: return null
    if (c != '`' && c != '~') return null
    val run = rest.takeWhile { it == c }.length
    if (run < 3 || run > MAX_FENCE_RUN) return null
    val info = rest.substring(run).trim()
    if (c == '`' && info.contains('`')) return null
    val language = info.takeWhile { !it.isWhitespace() }.ifEmpty { null }
    return Fence(c, run, indent, language)
}

private fun isFenceClose(line: String, fence: Fence): Boolean {
    if (leadingSpaces(line) > 3) return false
    val rest = line.trim()
    return rest.length >= fence.run && rest.all { it == fence.char }
}

private fun heading(line: String): MdBlock.Heading? {
    if (leadingSpaces(line) > 3) return null
    val rest = line.trimStart()
    val level = rest.takeWhile { it == '#' }.length
    if (level !in 1..6) return null
    if (rest.length > level && rest[level] != ' ' && rest[level] != '\t') return null
    var text = rest.substring(level).trim()
    val closing = text.takeLastWhile { it == '#' }
    if (closing.isNotEmpty() && (closing.length == text.length || text[text.length - closing.length - 1] == ' ')) {
        text = text.dropLast(closing.length).trimEnd()
    }
    return MdBlock.Heading(level, MarkdownParser.parseInlines(text))
}

private fun isBreak(line: String): Boolean {
    if (leadingSpaces(line) > 3) return false
    val t = line.trim()
    if (t.length < 3 || t.length > MAX_BREAK_RUN) return false
    val c = t[0]
    return (c == '-' || c == '*' || c == '_') && t.all { it == c }
}

private fun quoteContent(line: String): String? {
    if (leadingSpaces(line) > 3) return null
    val rest = line.trimStart()
    if (!rest.startsWith('>')) return null
    return rest.substring(1).removePrefix(" ")
}

private fun listItem(line: String): ParsedItem? {
    val indent = leadingSpaces(line)
    val rest = line.trimStart()
    if (rest.isEmpty()) return null
    val c = rest[0]
    if (c == '-' || c == '*' || c == '+') {
        if (rest.length == 1) return ParsedItem(indent, false, 0, "")
        if (rest[1] != ' ' && rest[1] != '\t') return null
        return ParsedItem(indent, false, 0, rest.substring(2).trim())
    }
    val digits = rest.takeWhile { it in '0'..'9' }.length
    if (digits !in 1..9 || rest.length <= digits) return null
    val marker = rest[digits]
    if (marker != '.' && marker != ')') return null
    val after = digits + 1
    if (rest.length > after && rest[after] != ' ' && rest[after] != '\t') return null
    return ParsedItem(indent, true, rest.substring(0, digits).toInt(), rest.substring(after).trim())
}

private fun isTableStart(line: String, next: String): Boolean {
    if (!line.contains('|') || !next.contains('|')) return false
    val separator = splitCells(next)
    if (separator.isEmpty() || separator.size > MAX_TABLE_COLUMNS || !separator.all(::isSeparatorCell)) return false
    return splitCells(line).size == separator.size
}

private fun isSeparatorCell(cell: String): Boolean {
    val core = cell.removePrefix(":").removeSuffix(":")
    return core.isNotEmpty() && core.all { it == '-' }
}

// Splits a table row on unescaped pipes; `\|` becomes a literal `|` in the cell (GFM).
private fun splitCells(line: String): List<String> {
    var t = line.trim()
    if (t.startsWith('|')) t = t.substring(1)
    if (t.endsWith('|') && !t.endsWith("\\|")) t = t.dropLast(1)
    val cells = ArrayList<String>()
    val cell = StringBuilder()
    var i = 0
    while (i < t.length) {
        val c = t[i]
        if (c == '\\' && i + 1 < t.length && t[i + 1] == '|') {
            cell.append('|')
            i += 2
            continue
        }
        if (c == '|') {
            cells += cell.toString().trim()
            cell.clear()
        } else {
            cell.append(c)
        }
        i++
    }
    cells += cell.toString().trim()
    return cells
}

// ---------------------------------------------------------------------------------------
// Inlines

private const val MAX_TARGET_SCAN = 2048 // link destinations and autolinks longer than this are text

private class InlineParser(private val s: String) {
    private sealed class Item {
        class Txt(val sb: StringBuilder) : Item()
        class Node(val inline: MdInline, val depth: Int) : Item()
        class Delim(val char: Char, val count: Int) : Item()
        class Bracket(val image: Boolean) : Item()
    }

    private val out = ArrayList<Item>()

    // Open emphasis delimiters by kind (`*`, `**`, `_`, `__`): indices into [out].
    private val openers = Array(4) { ArrayList<Int>() }
    private val brackets = ArrayList<Int>()

    // Backtick run length -> position from which a search for a closer of that length failed.
    private val noCloserFrom = HashMap<Int, Int>()

    fun parse(): List<MdInline> {
        val n = s.length
        var i = 0
        while (i < n) {
            val c = s[i]
            i = when {
                c == '\\' && i + 1 < n && isAsciiPunctuation(s[i + 1]) -> {
                    text(s[i + 1])
                    i + 2
                }
                c == '`' -> codeSpan(i)
                c == '<' -> autolink(i)
                c == '*' || c == '_' -> delimiterRun(i)
                c == '!' && i + 1 < n && s[i + 1] == '[' -> {
                    out += Item.Bracket(image = true)
                    brackets += out.lastIndex
                    i + 2
                }
                c == '[' -> {
                    out += Item.Bracket(image = false)
                    brackets += out.lastIndex
                    i + 1
                }
                c == ']' -> closeBracket(i)
                else -> {
                    text(c)
                    i + 1
                }
            }
        }
        return take(0).first
    }

    private fun text(c: Char) {
        val last = out.lastOrNull()
        if (last is Item.Txt) last.sb.append(c) else out += Item.Txt(StringBuilder().append(c))
    }

    private fun text(str: String) {
        val last = out.lastOrNull()
        if (last is Item.Txt) last.sb.append(str) else out += Item.Txt(StringBuilder(str))
    }

    private fun codeSpan(start: Int): Int {
        var end = start
        while (end < s.length && s[end] == '`') end++
        val run = end - start
        val failedFrom = noCloserFrom[run]
        if (failedFrom == null || failedFrom > end) {
            var j = end
            while (j < s.length) {
                if (s[j] != '`') {
                    j++
                    continue
                }
                var k = j
                while (k < s.length && s[k] == '`') k++
                if (k - j == run) {
                    var content = s.substring(end, j)
                    if (content.length >= 2 && content.startsWith(' ') && content.endsWith(' ') && content.isNotBlank()) {
                        content = content.substring(1, content.length - 1)
                    }
                    out += Item.Node(MdInline.Code(content), 0)
                    return k
                }
                j = k
            }
            noCloserFrom[run] = end
        }
        text(s.substring(start, end))
        return end
    }

    private fun autolink(start: Int): Int {
        var j = start + 1
        while (j < s.length && j - start <= MAX_TARGET_SCAN) {
            val c = s[j]
            if (c == '>' || c == '<' || c == ' ' || c == '\t' || c == '\n') break
            j++
        }
        if (j < s.length && s[j] == '>' && hasScheme(s, start + 1, j)) {
            val target = s.substring(start + 1, j)
            out += Item.Node(MdInline.Link(listOf(MdInline.Text(target)), target, isOpenableLink(target)), 1)
            return j + 1
        }
        text('<')
        return start + 1
    }

    private fun delimiterRun(start: Int): Int {
        val c = s[start]
        var end = start
        while (end < s.length && s[end] == c) end++
        val count = end - start
        val before = if (start > 0) s[start - 1] else ' '
        val after = if (end < s.length) s[end] else ' '
        var canOpen = !after.isWhitespace()
        var canClose = !before.isWhitespace()
        if (c == '_') {
            canOpen = canOpen && !before.isLetterOrDigit()
            canClose = canClose && !after.isLetterOrDigit()
        }
        if (count > 2 || (!canOpen && !canClose)) {
            text(s.substring(start, end))
            return end
        }
        val kind = (if (c == '*') 0 else 2) + (count - 1)
        val stack = openers[kind]
        val floor = brackets.lastOrNull() ?: -1
        if (canClose && stack.isNotEmpty() && stack.last() > floor) {
            val opener = stack.last()
            val (children, depth) = take(opener + 1)
            out.removeAt(opener)
            dropOpenersFrom(opener)
            val nested = if (depth + 1 > MarkdownParser.MAX_NESTING) listOf(MdInline.Text(children.plainText())) else children
            val node = if (count == 2) MdInline.Strong(nested) else MdInline.Emphasis(nested)
            out += Item.Node(node, if (nested === children) depth + 1 else 1)
            return end
        }
        if (canOpen) {
            out += Item.Delim(c, count)
            stack += out.lastIndex
        } else {
            text(s.substring(start, end))
        }
        return end
    }

    private fun closeBracket(at: Int): Int {
        if (brackets.isEmpty()) {
            text(']')
            return at + 1
        }
        val opener = brackets.removeAt(brackets.lastIndex)
        val destination = destination(at + 1)
        if (destination == null) {
            text(']')
            return at + 1
        }
        val (target, end) = destination
        val image = (out[opener] as Item.Bracket).image
        val (children, depth) = take(opener + 1)
        out.removeAt(opener)
        dropOpenersFrom(opener)
        if (image) {
            out += Item.Node(MdInline.Image(children.plainText(), target), 0)
        } else {
            val nested = if (depth + 1 > MarkdownParser.MAX_NESTING) listOf(MdInline.Text(children.plainText())) else children
            out += Item.Node(MdInline.Link(nested, target, isOpenableLink(target)), if (nested === children) depth + 1 else 1)
            brackets.clear() // no links inside links: earlier `[` stay text
        }
        return end
    }

    // `(target)` or `(<target with spaces>)`, optionally with a quoted title, starting at [p].
    private fun destination(p: Int): Pair<String, Int>? {
        if (p >= s.length || s[p] != '(') return null
        var j = skipSpaces(p + 1)
        val target: String
        if (j < s.length && s[j] == '<') {
            val start = j + 1
            j = start
            while (j < s.length && j - start <= MAX_TARGET_SCAN && s[j] != '>' && s[j] != '<' && s[j] != '\n') j++
            if (j >= s.length || s[j] != '>') return null
            target = s.substring(start, j)
            j++
        } else {
            val start = j
            var depth = 0
            while (j < s.length) {
                if (j - start > MAX_TARGET_SCAN) return null
                val c = s[j]
                if (c == ' ' || c == '\t' || c == '\n') break
                if (c == '[' || c == ']') return null // keeps repeated `](` scans short
                if (c == '\\' && j + 1 < s.length) {
                    j += 2
                    continue
                }
                if (c == '(') depth++
                if (c == ')') {
                    if (depth == 0) break
                    depth--
                }
                j++
            }
            target = s.substring(start, minOf(j, s.length))
        }
        j = skipSpaces(j)
        if (j < s.length && (s[j] == '"' || s[j] == '\'')) {
            val quote = s[j]
            val start = j
            j++
            while (j < s.length && j - start <= MAX_TARGET_SCAN && s[j] != quote) j++
            if (j >= s.length || s[j] != quote) return null
            j = skipSpaces(j + 1)
        }
        if (j >= s.length || s[j] != ')') return null
        return target to j + 1
    }

    private fun skipSpaces(from: Int): Int {
        var j = from
        while (j < s.length && (s[j] == ' ' || s[j] == '\t') && j - from <= MAX_TARGET_SCAN) j++
        return j
    }

    private fun dropOpenersFrom(index: Int) {
        for (stack in openers) {
            while (stack.isNotEmpty() && stack.last() >= index) stack.removeAt(stack.lastIndex)
        }
        while (brackets.isNotEmpty() && brackets.last() >= index) brackets.removeAt(brackets.lastIndex)
    }

    // Removes out[from..] and returns it as inlines (open markers become text) with its nesting depth.
    private fun take(from: Int): Pair<List<MdInline>, Int> {
        val result = ArrayList<MdInline>()
        val pending = StringBuilder()
        var depth = 0
        for (k in from until out.size) {
            when (val item = out[k]) {
                is Item.Txt -> pending.append(item.sb)
                is Item.Delim -> repeat(item.count) { pending.append(item.char) }
                is Item.Bracket -> pending.append(if (item.image) "![" else "[")
                is Item.Node -> {
                    if (pending.isNotEmpty()) {
                        result += MdInline.Text(pending.toString())
                        pending.clear()
                    }
                    result += item.inline
                    depth = maxOf(depth, item.depth)
                }
            }
        }
        if (pending.isNotEmpty()) result += MdInline.Text(pending.toString())
        while (out.size > from) out.removeAt(out.lastIndex)
        dropOpenersFrom(from)
        return result to depth
    }
}

private fun isAsciiPunctuation(c: Char): Boolean = c in '!'..'/' || c in ':'..'@' || c in '['..'`' || c in '{'..'~'

// A URI scheme of 2..32 characters followed by ':' at s[from..until).
private fun hasScheme(s: String, from: Int, until: Int): Boolean {
    var j = from
    if (j >= until || !s[j].isAsciiLetter()) return false
    j++
    while (j < until && (s[j].isAsciiLetter() || s[j] in '0'..'9' || s[j] == '+' || s[j] == '.' || s[j] == '-')) j++
    val length = j - from
    return length in 2..32 && j < until && s[j] == ':'
}

private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'
