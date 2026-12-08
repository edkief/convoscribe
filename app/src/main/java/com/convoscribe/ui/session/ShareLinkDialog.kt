package com.convoscribe.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.convoscribe.R
import com.convoscribe.sync.ShareLink
import com.convoscribe.ui.theme.AppTheme
import java.text.DateFormat
import java.util.Date

/** The session screen's share-link hooks (issue #197); the action shows only when [state] says it is available. */
data class ShareLinkUi(
    val state: ShareLinkState = ShareLinkState(),
    val hasAudio: Boolean = false,
    val onOpen: () -> Unit = {},
    val onCreate: (includeAudio: Boolean, allowQuestions: Boolean) -> Unit = { _, _ -> },
    val onSend: (ShareLink) -> Unit = {},
    val onRevoke: (ShareLink) -> Unit = {},
    val onClose: () -> Unit = {}
)

/**
 * *Share link* (issue #197): a link on the sync server that opens a
 * read-only copy of the session for anyone signed in to that server.
 * Make one, with the recording or without and letting viewers ask
 * questions or not; it goes to the share sheet, where it can also be
 * copied. The session's links are listed to send again or revoke.
 */
@Composable
internal fun ShareLinkDialog(ui: ShareLinkUi, onDismiss: () -> Unit) {
    var includeAudio by rememberSaveable { mutableStateOf(true) }
    var allowQuestions by rememberSaveable { mutableStateOf(false) }
    var revoking by rememberSaveable { mutableStateOf<String?>(null) }
    val state = ui.state
    LaunchedEffect(Unit) { ui.onOpen() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.share_link_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppTheme.spacing.xs)
            ) {
                Text(
                    text = stringResource(R.string.share_link_explain),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (ui.hasAudio) {
                    ChoiceRow(
                        label = stringResource(R.string.share_link_with_audio),
                        selected = includeAudio,
                        role = Role.RadioButton,
                        onClick = { includeAudio = true }
                    )
                    ChoiceRow(
                        label = stringResource(R.string.share_link_without_audio),
                        selected = !includeAudio,
                        role = Role.RadioButton,
                        onClick = { includeAudio = false }
                    )
                }
                ChoiceRow(
                    label = stringResource(R.string.share_link_questions),
                    selected = allowQuestions,
                    role = Role.Checkbox,
                    onClick = { allowQuestions = !allowQuestions }
                )
                Button(
                    onClick = { ui.onCreate(ui.hasAudio && includeAudio, allowQuestions) },
                    enabled = !state.busy
                ) {
                    val label = if (state.busy) R.string.share_link_working else R.string.share_link_create
                    Text(text = stringResource(label))
                }
                state.error?.let { error ->
                    Text(
                        text = stringResource(error.message()),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (state.loading && !state.loaded) {
                    Text(
                        text = stringResource(R.string.share_link_loading),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state.links.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.share_link_existing),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = AppTheme.spacing.s)
                    )
                    state.links.forEach { link ->
                        HorizontalDivider()
                        LinkRow(
                            link = link,
                            confirming = revoking == link.id,
                            busy = state.busy,
                            onSend = { ui.onSend(link) },
                            onAskRevoke = { revoking = link.id },
                            onKeep = { revoking = null },
                            onRevoke = {
                                revoking = null
                                ui.onRevoke(link)
                            }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.share_link_done))
            }
        }
    )
}

@Composable
private fun LinkRow(
    link: ShareLink,
    confirming: Boolean,
    busy: Boolean,
    onSend: () -> Unit,
    onAskRevoke: () -> Unit,
    onKeep: () -> Unit,
    onRevoke: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = AppTheme.spacing.xs)) {
        Text(
            text = stringResource(
                when {
                    link.includeAudio && link.allowQuestions -> R.string.share_link_kind_audio_questions
                    link.includeAudio -> R.string.share_link_kind_audio
                    link.allowQuestions -> R.string.share_link_kind_text_questions
                    else -> R.string.share_link_kind_text
                }
            ),
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            text = stringResource(
                R.string.share_link_made,
                DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(link.createdAt)),
                pluralStringResource(R.plurals.share_link_viewers, link.viewers, link.viewers)
            ) + if (link.available) "" else " · " + stringResource(R.string.share_link_in_trash),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (confirming) {
                Text(
                    text = stringResource(R.string.share_link_revoke_confirm),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onKeep) { Text(text = stringResource(R.string.share_link_keep)) }
                TextButton(onClick = onRevoke, enabled = !busy) {
                    Text(text = stringResource(R.string.share_link_revoke), color = MaterialTheme.colorScheme.error)
                }
            } else {
                TextButton(onClick = onSend) { Text(text = stringResource(R.string.share_link_send)) }
                TextButton(onClick = onAskRevoke, enabled = !busy) {
                    Text(text = stringResource(R.string.share_link_revoke))
                }
            }
        }
    }
}

private fun ShareLinkError.message(): Int = when (this) {
    ShareLinkError.OFFLINE -> R.string.share_link_error_offline
    ShareLinkError.NOT_ON_SERVER -> R.string.share_link_error_not_on_server
    ShareLinkError.FAILED -> R.string.share_link_error_failed
}
