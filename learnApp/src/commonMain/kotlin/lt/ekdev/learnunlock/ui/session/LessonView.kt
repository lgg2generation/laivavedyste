package lt.ekdev.learnunlock.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import lt.ekdev.learnunlock.domain.markdown.MarkdownParser
import lt.ekdev.learnunlock.domain.session.LessonInfo
import lt.ekdev.learnunlock.text.Strings
import lt.ekdev.learnunlock.ui.markdown.LinkTargetButton
import lt.ekdev.learnunlock.ui.markdown.markdownItems

private const val LESSON_TYPE_TEXT = "text"

/**
 * A lesson in one lazy list: title, the Markdown body of a text lesson (or the media URL
 * as a link button for other types until #8), and "I've read it" or "Back to the cards".
 */
@Composable
fun LessonView(lesson: LessonInfo, isNewLesson: Boolean, onDone: () -> Unit) {
    val blocks = remember(lesson.id, lesson.bodyMd) { MarkdownParser.parse(lesson.bodyMd.orEmpty()) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(text = lesson.title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
        }
        val media = lesson.mediaUrl
        if (lesson.type == LESSON_TYPE_TEXT || media == null) {
            markdownItems(blocks)
        } else {
            item { LinkTargetButton(media) }
        }
        item {
            Button(
                onClick = onDone,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(text = if (isNewLesson) Strings.sessionLessonRead else Strings.sessionBackToCards)
            }
        }
    }
}
