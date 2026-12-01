package lt.ekdev.learnunlock.testing

import kotlinx.datetime.TimeZone

/**
 * The "standard inbox" of FR-22's scenarios as `GET /inbox` JSON: M (added by hand),
 * P (pipeline draft with 4 cards, the last multiple choice) and D (weekly digest).
 */
object StandardInbox {
    const val M = "a1000000-0000-4000-8000-000000000001"
    const val P = "a2000000-0000-4000-8000-000000000002"
    const val D = "a3000000-0000-4000-8000-000000000003"
    const val TOPIC = "f0000000-0000-4000-8000-000000000000"
    val pCards = (1..4).map { "c0000000-0000-4000-8000-00000000000$it" }

    const val URL = "http://minipc.tail1234.ts.net:8000"

    /** A fixed 43-character test token. */
    const val TOKEN = "TkN_7q-Zx3Lm9Pw2Rv5Ys8Ub1Hd4Jf6Gk0Ac3Ee5Ii7"

    val vilnius: TimeZone = TimeZone.of("Europe/Vilnius")

    fun lesson(
        id: String,
        title: String,
        createdAt: String,
        status: String = "inbox",
        body: String? = "Body of $title",
        type: String = "text",
        mediaUrl: String? = null,
        sourceUrl: String? = null,
    ): String =
        """{"id":"$id","topic_id":"$TOPIC","type":"$type","title":${str(title)},"body_md":${str(body)},""" +
            """"media_url":${str(mediaUrl)},"video_start_s":null,"video_end_s":null,"source_url":${str(sourceUrl)},""" +
            """"status":"$status","position":0,"created_at":"$createdAt","updated_at":"$createdAt"}"""

    fun card(
        id: String,
        lessonId: String,
        type: String = "recall",
        prompt: String = "Prompt $id",
        answer: String? = "Answer",
        options: List<String>? = null,
    ): String =
        """{"id":"$id","lesson_id":"$lessonId","type":"$type","prompt":${str(prompt)},"answer":${str(answer)},""" +
            """"explanation":"Because","options":${options?.joinToString(",", "[", "]") { str(it) } ?: "null"},""" +
            """"stability":null,"difficulty":null,"due":"2026-12-01T10:00:00Z","state":"new","step":0,""" +
            """"reps":0,"lapses":0,"last_review":null,"created_at":"2026-12-01T10:00:00Z","updated_at":"2026-12-01T10:00:00Z"}"""

    fun ingest(url: String, relevance: Int?, reason: String?): String =
        """{"item_id":"e0000000-0000-4000-8000-000000000000","url":${str(url)},"relevance":${relevance ?: "null"},"reason":${str(reason)}}"""

    fun entry(lesson: String, cards: List<String> = emptyList(), ingest: String? = null): String =
        """{"lesson":$lesson,"cards":[${cards.joinToString(",")}],"ingest":${ingest ?: "null"}}"""

    val m = entry(lesson(M, "Notes on FSRS", "2026-12-01T11:00:00Z"))
    val p = entry(
        lesson(P, "MCP transport changes", "2026-12-01T10:00:00Z", sourceUrl = "https://Example.com/mcp"),
        cards = pCards.take(3).map { card(it, P) } +
            card(pCards[3], P, type = "multiple_choice", answer = "stdio", options = listOf("stdio", "HTTP+SSE", "gRPC")),
        ingest = ingest("https://Example.com/mcp", 8, "MCP spec change"),
    )
    val d = entry(lesson(D, "Skipped in 2026-W49", "2026-11-30T22:30:00Z", body = "- item one\n- item two"))

    fun list(vararg entries: String): String = entries.joinToString(",", "[", "]")

    val standard: String = list(m, p, d)

    /** A JSON string literal (or `null`). */
    fun str(s: String?): String {
        if (s == null) return "null"
        val sb = StringBuilder("\"")
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c.code < 0x20 || c.code in 0x7F..0x9F || c.isSurrogate() || c.code > 0x7E ->
                    sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }
}
