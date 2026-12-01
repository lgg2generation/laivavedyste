package lt.ekdev.learnunlock.domain.markdown

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import lt.ekdev.learnunlock.domain.markdown.MdBlock.CodeBlock
import lt.ekdev.learnunlock.domain.markdown.MdBlock.Heading
import lt.ekdev.learnunlock.domain.markdown.MdBlock.ListBlock
import lt.ekdev.learnunlock.domain.markdown.MdBlock.Paragraph
import lt.ekdev.learnunlock.domain.markdown.MdBlock.Quote
import lt.ekdev.learnunlock.domain.markdown.MdBlock.Table
import lt.ekdev.learnunlock.domain.markdown.MdBlock.ThematicBreak
import lt.ekdev.learnunlock.domain.markdown.MdInline.Code
import lt.ekdev.learnunlock.domain.markdown.MdInline.Emphasis
import lt.ekdev.learnunlock.domain.markdown.MdInline.Image
import lt.ekdev.learnunlock.domain.markdown.MdInline.Strong
import lt.ekdev.learnunlock.domain.markdown.MdInline.Text

/** FR-18: the Markdown subset of lessons, parsed without interpreting HTML or loading images. */
class MarkdownParserTest {

    private fun text(s: String) = listOf(Text(s))

    private fun paragraphOf(md: String): List<MdInline> {
        val blocks = MarkdownParser.parse(md)
        assertEquals(1, blocks.size, "expected one block for: $md")
        return (blocks.single() as Paragraph).content
    }

    @Test
    fun fr18_markdownBlocks() {
        val md = "# Title\n\nSome **bold**, *em* and `x*y`.\n\n```python\nx = 1  # **not bold**\n```\n\n" +
            "- a\n  - a1\n- b\n\n1. one\n2. two\n\n> quoted\n\n---\n\n" +
            "| Status | Retry? |\n|---|:---:|\n| 429 | Yes |\n| 400 |\n"

        val blocks = MarkdownParser.parse(md)

        assertEquals(
            listOf(
                Heading(1, text("Title")),
                Paragraph(
                    listOf(
                        Text("Some "), Strong(text("bold")), Text(", "), Emphasis(text("em")),
                        Text(" and "), Code("x*y"), Text("."),
                    ),
                ),
                CodeBlock("python", "x = 1  # **not bold**"),
                ListBlock(
                    ordered = false,
                    start = 1,
                    items = listOf(
                        MdListItem(0, ordered = false, number = 0, content = text("a")),
                        MdListItem(1, ordered = false, number = 0, content = text("a1")),
                        MdListItem(0, ordered = false, number = 0, content = text("b")),
                    ),
                ),
                ListBlock(
                    ordered = true,
                    start = 1,
                    items = listOf(
                        MdListItem(0, ordered = true, number = 1, content = text("one")),
                        MdListItem(0, ordered = true, number = 2, content = text("two")),
                    ),
                ),
                Quote(text("quoted")),
                ThematicBreak,
                Table(
                    header = listOf(text("Status"), text("Retry?")),
                    rows = listOf(
                        listOf(text("429"), text("Yes")),
                        listOf(text("400"), emptyList()),
                    ),
                ),
            ),
            blocks,
        )

        assertEquals(listOf(CodeBlock(null, "x\n\n# not a heading")), MarkdownParser.parse("```\nx\n\n# not a heading"))
    }

    @Test
    fun fr18_linksShowTheirTargetOnlyWebLinksOpen() {
        val md = "[docs](https://example.org/a) [bad](javascript:alert(1)) [file](file:///etc/passwd) " +
            "[rel](/x) <https://x.org/p> [HTTP](HTTP://Example.org)"

        val links = MarkdownParser.parse(md).single().links()

        assertEquals(
            listOf("https://example.org/a", "javascript:alert(1)", "file:///etc/passwd", "/x", "https://x.org/p", "HTTP://Example.org"),
            links.map { it.target },
        )
        assertEquals(listOf(true, false, false, false, true, true), links.map { it.openable })
        assertEquals(text("docs"), links[0].children)
    }

    @Test
    fun fr18_lookAlikeLinkTargetsDoNotOpen() {
        val targets = listOf(
            "https://example.org/\u202Egnp.exe",
            "https://example.org/a\u0007",
            "https://example.org/\u061Cx",
            "https://example.org/\uDB40\uDC41x", // tag LATIN CAPITAL LETTER A, U+E0041
            "https://example.org/\u3164x",
        )
        val md = targets.joinToString(" ") { "[x]($it)" } + " [z](<https://example.org/a b>)"

        val links = MarkdownParser.parse(md).single().links()

        assertEquals(targets + "https://example.org/a b", links.map { it.target })
        assertTrue(links.none { it.openable })
    }

    @Test
    fun fr18_hiddenCharactersInTargetsAreShownEscaped() {
        assertEquals("https://example.org/\\u202Egnp.exe", visibleTarget("https://example.org/\u202Egnp.exe"))
        assertEquals("https://example.org/a\\u0007", visibleTarget("https://example.org/a\u0007"))
        assertEquals("https://example.org/a b", visibleTarget("https://example.org/a b"))
        assertEquals("x\\u061Cy", visibleTarget("x\u061Cy"))
        assertEquals("x\\uDB40\\uDC41y", visibleTarget("x\uDB40\uDC41y"))
        assertEquals("x\\u115Fy", visibleTarget("x\u115Fy"))
    }

    @Test
    fun fr18_openableNeedsAWebSchemeAndAHost() {
        assertTrue(isOpenableLink("https://example.org"))
        assertTrue(isOpenableLink("http://host.ts.net:8000/x?y#z"))
        assertFalse(isOpenableLink("https://"))
        assertFalse(isOpenableLink("https:///path"))
        assertFalse(isOpenableLink("https://user@/x"))
        assertFalse(isOpenableLink("https://user@example.org/x"))
        assertFalse(isOpenableLink("https://example.org\\@evil.example/x"))
        assertFalse(isOpenableLink("https://b\u00FCcher.de"))
        assertTrue(isOpenableLink("https://example.org/a@b"))
        assertFalse(isOpenableLink("https://exa\u200Bmple.org"))
        assertFalse(isOpenableLink("intent://scan#Intent;end"))
        assertFalse(isOpenableLink("data:text/html,x"))
        assertFalse(isOpenableLink("https://example.org/\u0085"))
        assertFalse(isOpenableLink("https://example.org/\u2066x"))
    }

    @Test
    fun fr18_parsingStaysLinear() {
        val inputs = listOf("*".repeat(100_000), "[".repeat(100_000), "`".repeat(100_000))
        for (input in inputs) {
            val started = TimeSource.Monotonic.markNow()
            val content = paragraphOf(input)
            assertTrue(started.elapsedNow() < 2.seconds, "parsing ${input.first()} x 100000 took ${started.elapsedNow()}")
            assertEquals(input, content.plainText())
        }

        val unit = "**a*_b_[c]("
        val started = TimeSource.Monotonic.markNow()
        val content = MarkdownParser.parse(unit.repeat(20_000)).flatMap { b -> (b as Paragraph).content }
        assertTrue(started.elapsedNow() < 2.seconds, "parsing the mixed input took ${started.elapsedNow()}")
        val plain = content.plainText()
        // Matched emphasis markers are markup; every other character is kept.
        for (c in "abc[](") {
            assertEquals(20_000, plain.count { it == c }, "count of '$c'")
        }
        assertEquals(20_000 * 5, plain.count { it == '*' || it == '_' } + markerChars(content), "emphasis characters")

        // A very wide header is not a table, and a table ends at a line without a pipe.
        val wide = "|" + "h|".repeat(3_300) + "\n|" + "-|".repeat(3_300) + "\n" + "|x|\n".repeat(5_000)
        val wideStart = TimeSource.Monotonic.markNow()
        val wideBlocks = MarkdownParser.parse(wide)
        assertTrue(wideStart.elapsedNow() < 2.seconds, "parsing the wide table took ${wideStart.elapsedNow()}")
        assertTrue(wideBlocks.none { it is Table }, "a 3300-column header made a table")

        val table = "|" + "h|".repeat(32) + "\n|" + "-|".repeat(32) + "\n" + "|x|\n".repeat(5_000) + "after\n"
        val tableStart = TimeSource.Monotonic.markNow()
        val tableBlocks = MarkdownParser.parse(table)
        assertTrue(tableStart.elapsedNow() < 2.seconds, "parsing the long table took ${tableStart.elapsedNow()}")
        val parsed = tableBlocks.first() as Table
        assertEquals(5_000, parsed.rows.size)
        assertTrue(parsed.rows.all { it.size == 32 })
        assertEquals(Paragraph(text("after")), tableBlocks.last())
    }

    // Characters of matched emphasis markers: 4 per strong, 2 per emphasis.
    private fun markerChars(inlines: List<MdInline>): Int = inlines.sumOf {
        when (it) {
            is Strong -> 4 + markerChars(it.children)
            is Emphasis -> 2 + markerChars(it.children)
            is MdInline.Link -> markerChars(it.children)
            else -> 0
        }
    }

    @Test
    fun fr18_imagesAndHtmlAreNotInterpreted() {
        val image = paragraphOf("![diagram](https://evil.example/x.png)")
        assertEquals(listOf(Image("diagram", "https://evil.example/x.png")), image)
        assertEquals(emptyList(), MarkdownParser.parse("![diagram](https://evil.example/x.png)").single().links())

        assertEquals(text("<img src=x onerror=alert(1)>"), paragraphOf("<img src=x onerror=alert(1)>"))
        assertEquals(text("<script>alert(1)</script>"), paragraphOf("<script>alert(1)</script>"))
        assertEquals(text("*not em*"), paragraphOf("\\*not em\\*"))
        assertEquals(text("**unclosed"), paragraphOf("**unclosed"))
    }

    @Test
    fun fr18_seedLessonShapes() {
        val md = "## Sort\n\n| A | B |\n|---|---|\n| `x \\| y` | No \u2014 fix |\n\nText after.\n\n" +
            "1. first\n   - nested\n2. second\ncontinued\n\nPara line one\nline two\n- interrupts"

        val blocks = MarkdownParser.parse(md)

        assertEquals(Heading(2, text("Sort")), blocks[0])
        val table = blocks[1] as Table
        assertEquals(listOf(Code("x | y")), table.rows.single()[0])
        assertEquals(text("No \u2014 fix"), table.rows.single()[1])
        assertEquals(Paragraph(text("Text after.")), blocks[2])
        val list = blocks[3] as ListBlock
        assertEquals(listOf(0, 1, 0), list.items.map { it.depth })
        assertEquals(listOf(1, 0, 2), list.items.map { it.number })
        assertEquals(text("second continued"), list.items[2].content)
        assertEquals(Paragraph(text("Para line one line two")), blocks[4])
        assertEquals(1, (blocks[5] as ListBlock).items.size)
    }

    @Test
    fun fr18_deepNestingIsBounded() {
        val md = "*a ".repeat(500) + "z" + " b*".repeat(500)

        val content = paragraphOf(md)

        fun depth(inlines: List<MdInline>): Int = inlines.maxOfOrNull {
            when (it) {
                is Strong -> 1 + depth(it.children)
                is Emphasis -> 1 + depth(it.children)
                is MdInline.Link -> 1 + depth(it.children)
                else -> 0
            }
        } ?: 0
        assertTrue(depth(content) <= MarkdownParser.MAX_NESTING, "depth ${depth(content)}")
        assertEquals(500, content.plainText().count { it == 'a' })
    }
}
