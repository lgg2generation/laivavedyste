package lt.ekdev.learnunlock.ui.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.domain.inbox.InboxAction
import lt.ekdev.learnunlock.domain.inbox.InboxCard
import lt.ekdev.learnunlock.domain.inbox.InboxEntry
import lt.ekdev.learnunlock.domain.inbox.InboxEvent
import lt.ekdev.learnunlock.domain.inbox.InboxPhase
import lt.ekdev.learnunlock.domain.inbox.InboxRowLines
import lt.ekdev.learnunlock.domain.inbox.inboxActions
import lt.ekdev.learnunlock.domain.inbox.inboxRowLines
import lt.ekdev.learnunlock.domain.inbox.safePlainText
import lt.ekdev.learnunlock.domain.markdown.MarkdownParser
import lt.ekdev.learnunlock.inbox.InboxController
import lt.ekdev.learnunlock.text.Strings
import lt.ekdev.learnunlock.ui.markdown.LinkTargetButton
import lt.ekdev.learnunlock.ui.markdown.markdownItems

private const val LESSON_TYPE_TEXT = "text"
private const val CARD_TYPE_CHOICE = "multiple_choice"

/**
 * The backend inbox (FR-22): drafts with Approve / Archive, a reading view, and the
 * loading, failed and not-configured states. Opening the screen reloads the list. Every
 * draft text is model-written: plain text through `safePlainText`, the body through
 * FR-18's Markdown renderer, URLs as [LinkTargetButton]s.
 */
@Composable
fun InboxScreen(
    controller: InboxController,
    onHome: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(controller) {
        controller.send(InboxEvent.Close)
        controller.send(InboxEvent.Load)
    }
    val state by controller.state.collectAsState()
    val zone = remember { TimeZone.currentSystemDefault() }
    val send: (InboxEvent) -> Unit = controller::send

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .safeDrawingPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onHome, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(text = Strings.sessionHome)
                }
                Text(
                    text = Strings.inboxTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                if (state.phase is InboxPhase.Loaded) {
                    TextButton(onClick = { send(InboxEvent.Load) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(text = Strings.inboxRefresh)
                    }
                }
            }
            state.message?.let { MessageBanner(it) { send(InboxEvent.DismissMessage) } }
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                when (val phase = state.phase) {
                    InboxPhase.Loading -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    InboxPhase.NotConfigured -> FailedView(Strings.inboxNotConfigured, send) {
                        Button(
                            onClick = onSettings,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text(text = Strings.settingsOpen)
                        }
                    }
                    is InboxPhase.Failed -> FailedView(phase.message, send)
                    is InboxPhase.Loaded -> {
                        val reading = phase.readingId?.let { id -> phase.entries.firstOrNull { it.id == id } }
                        if (reading != null) {
                            ReadingView(reading, zone, send)
                        } else {
                            ListView(phase, zone, send)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBanner(message: String, onDismiss: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            )
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(text = Strings.inboxDismiss)
            }
        }
    }
}

@Composable
private fun FailedView(message: String, send: (InboxEvent) -> Unit, extra: @Composable () -> Unit = {}) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text = message, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
        Button(
            onClick = { send(InboxEvent.Load) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(text = Strings.inboxTryAgain)
        }
        extra()
    }
}

@Composable
private fun ListView(phase: InboxPhase.Loaded, zone: TimeZone, send: (InboxEvent) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (phase.refreshing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (phase.entries.isEmpty()) {
            Text(
                text = Strings.inboxNoDrafts,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(phase.entries, key = { it.id }) { entry -> InboxRow(entry, zone, send) }
        }
    }
}

@Composable
private fun InboxRow(entry: InboxEntry, zone: TimeZone, send: (InboxEvent) -> Unit) {
    val lines = remember(entry, zone) { inboxRowLines(entry, zone) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = Strings.inboxReadDraft, role = Role.Button) { send(InboxEvent.Open(entry.id)) },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            RowLines(lines, compact = true)
            ActionButtons(entry, send)
        }
    }
}

/** Title first, then source, relevance, reason and date; in a list row title and reason are capped. */
@Composable
private fun RowLines(lines: InboxRowLines, compact: Boolean) {
    LineText(lines.title, isTitle = true, maxLines = if (compact) 2 else Int.MAX_VALUE)
    LineText(lines.source, isTitle = false, maxLines = if (compact) 1 else Int.MAX_VALUE)
    lines.relevance?.let { LineText(it, isTitle = false, maxLines = if (compact) 1 else Int.MAX_VALUE) }
    lines.reason?.let { LineText(it, isTitle = false, maxLines = if (compact) 3 else Int.MAX_VALUE) }
    LineText(lines.date, isTitle = false, maxLines = if (compact) 1 else Int.MAX_VALUE)
}

@Composable
private fun LineText(text: String, isTitle: Boolean, maxLines: Int) {
    val colors = MaterialTheme.colorScheme
    Text(
        text = text,
        style = if (isTitle) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
        color = if (isTitle) colors.onSurface else colors.onSurfaceVariant,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ActionButtons(entry: InboxEntry, send: (InboxEvent) -> Unit) {
    val actions = inboxActions(entry)
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (InboxAction.APPROVE in actions) {
            Button(
                onClick = { send(InboxEvent.Act(entry.id, InboxAction.APPROVE)) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) {
                Text(text = Strings.inboxApprove)
            }
        }
        if (InboxAction.ARCHIVE in actions) {
            OutlinedButton(
                onClick = { send(InboxEvent.Act(entry.id, InboxAction.ARCHIVE)) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) {
                Text(text = Strings.inboxArchive)
            }
        }
    }
}

@Composable
private fun ReadingView(entry: InboxEntry, zone: TimeZone, send: (InboxEvent) -> Unit) {
    val lines = remember(entry, zone) { inboxRowLines(entry, zone) }
    val blocks = remember(entry.id, entry.bodyMd) { MarkdownParser.parse(entry.bodyMd.orEmpty()) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            TextButton(onClick = { send(InboxEvent.Close) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(text = Strings.inboxBack)
            }
        }
        item { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { RowLines(lines, compact = false) } }
        val source = entry.ingest?.url ?: entry.sourceUrl
        if (source != null) item { LinkTargetButton(source) }
        val media = entry.mediaUrl
        if (entry.type == LESSON_TYPE_TEXT || media == null) {
            markdownItems(blocks)
        } else {
            item { LinkTargetButton(media) }
        }
        cardItems(entry.cards)
        item { ActionButtons(entry, send) }
        item {
            OutlinedButton(
                onClick = { send(InboxEvent.Close) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(text = Strings.inboxBack)
            }
        }
    }
}

private fun LazyListScope.cardItems(cards: List<InboxCard>) {
    if (cards.isEmpty()) return
    item {
        Text(
            text = Strings.inboxCards,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
    items(cards, key = { it.id }) { card -> DraftCard(card) }
}

@Composable
private fun DraftCard(card: InboxCard) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(text = safePlainText(card.prompt), style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
            val options = card.options
            if (card.type == CARD_TYPE_CHOICE && options != null) {
                for (option in options) {
                    val marked = option == card.answer
                    Text(
                        text = safePlainText(option) + if (marked) " " + Strings.inboxCorrectOption else "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (marked) colors.primary else colors.onSurfaceVariant,
                    )
                }
            } else {
                card.answer?.let {
                    Text(
                        text = Strings.sessionAnswer + ": " + safePlainText(it),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            card.explanation?.takeIf { it.isNotBlank() }?.let {
                Text(
                    text = Strings.sessionWhy + ": " + safePlainText(it),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}
