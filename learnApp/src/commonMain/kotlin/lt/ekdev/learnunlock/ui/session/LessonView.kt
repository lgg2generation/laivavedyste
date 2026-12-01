package lt.ekdev.learnunlock.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import lt.ekdev.learnunlock.domain.markdown.MarkdownParser
import lt.ekdev.learnunlock.domain.media.LessonMedia
import lt.ekdev.learnunlock.domain.session.LessonInfo
import lt.ekdev.learnunlock.domain.session.LessonType
import lt.ekdev.learnunlock.media.LessonImageLoader
import lt.ekdev.learnunlock.session.SessionAction
import lt.ekdev.learnunlock.text.Strings
import lt.ekdev.learnunlock.ui.markdown.LinkTargetButton
import lt.ekdev.learnunlock.ui.markdown.markdownItems
import lt.ekdev.learnunlock.ui.media.LessonImageView
import lt.ekdev.learnunlock.ui.media.rememberLessonImage
import lt.ekdev.learnunlock.ui.media.VideoLessonPanel

/**
 * A lesson: title and the Markdown body of a text lesson (the media URL as a link button
 * for a link lesson) in one lazy list, ending with "I've read it" or "Back to the cards".
 * A youtube lesson ([LessonMedia.Video]) has the player panel fixed above the list, so
 * scrolling never recycles the player, and its button in that panel (FR-16); an image
 * lesson shows its picture above the body (FR-23).
 */
@Composable
fun LessonView(
    lesson: LessonInfo,
    media: LessonMedia,
    isNewLesson: Boolean,
    onDone: () -> Unit,
    send: (SessionAction) -> Unit,
    imageLoader: LessonImageLoader,
) {
    val blocks = remember(lesson.id, lesson.bodyMd) { MarkdownParser.parse(lesson.bodyMd.orEmpty()) }
    val doneLabel = if (isNewLesson) Strings.sessionLessonRead else Strings.sessionBackToCards
    when (media) {
        is LessonMedia.Video -> Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            VideoLessonPanel(
                watch = media.watch,
                isNewLesson = isNewLesson,
                doneLabel = if (isNewLesson) Strings.videoMarkWatched else Strings.sessionBackToCards,
                onDone = onDone,
                send = send,
            )
            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                titleItem(lesson.title)
                markdownItems(blocks)
            }
        }
        is LessonMedia.Image -> {
            val image = rememberLessonImage(lesson.id, media.url, media.mayLoad, imageLoader)
            LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                titleItem(lesson.title)
                item(key = "image") { LessonImageView(media.url, media.mayLoad, image) }
                markdownItems(blocks)
                doneItem(doneLabel, onDone)
            }
        }
        LessonMedia.None -> LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            titleItem(lesson.title)
            val url = lesson.mediaUrl
            if (lesson.type == LessonType.TEXT || url == null) {
                markdownItems(blocks)
            } else {
                item { LinkTargetButton(url) }
            }
            doneItem(doneLabel, onDone)
        }
    }
}

private fun LazyListScope.titleItem(title: String) {
    item {
        Text(text = title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
    }
}

private fun LazyListScope.doneItem(label: String, onDone: () -> Unit) {
    item {
        Button(
            onClick = onDone,
            modifier = Modifier
                .padding(top = 8.dp)
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text(text = label)
        }
    }
}
