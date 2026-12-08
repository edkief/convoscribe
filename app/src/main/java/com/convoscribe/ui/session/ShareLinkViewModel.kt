package com.convoscribe.ui.session

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.convoscribe.TAG
import com.convoscribe.sync.ShareApi
import com.convoscribe.sync.ShareLink
import com.convoscribe.sync.SyncException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException

/** Why a share-link request failed, for the dialog to say. */
enum class ShareLinkError {
    /** The server was not reached. */
    OFFLINE,

    /** The server doesn't have the session (any more), or no longer offers sharing. */
    NOT_ON_SERVER,

    /** Anything else the server answered. */
    FAILED
}

/**
 * What the *Share link* dialog shows (issue #197). [available]: the
 * session has synced and the server offers sharing, so the action shows
 * at all. [links] are the session's links, once [loaded].
 */
data class ShareLinkState(
    val available: Boolean = false,
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val busy: Boolean = false,
    val links: List<ShareLink> = emptyList(),
    val error: ShareLinkError? = null
)

/**
 * A session's links on the sync server (issue #197): whether it can be
 * shared, its links, and making, sending and revoking them through
 * [ShareApi] (the server's `/api/sync/v1/shares`, issue #195). Nothing
 * is stored on the device: the server keeps the links.
 *
 * [syncId] is the session's sync id, [synced] the sync ids the server
 * has; [api] is the server to ask, or `null` when none is set up.
 * [sendLink] carries each link to send to the share sheet.
 */
class ShareLinkViewModel(
    syncId: Flow<String?>,
    synced: Flow<Set<String>>,
    private val api: () -> ShareApi?
) : ViewModel() {

    private val _state = MutableStateFlow(ShareLinkState())
    val state: StateFlow<ShareLinkState> = _state.asStateFlow()

    private val sends = Channel<String>(Channel.BUFFERED)
    val sendLink: Flow<String> = sends.receiveAsFlow()

    /** The session's sync id once it has synced, else null. */
    private var current: String? = null

    /** Whether the server said it offers sharing; asked once per screen. */
    private var offered: Boolean? = null

    init {
        viewModelScope.launch {
            combine(syncId, synced) { id, ids -> id?.takeIf { it in ids } }
                .distinctUntilChanged()
                .collect { id ->
                    current = id
                    if (id == null) {
                        _state.update { it.copy(available = false) }
                    } else {
                        _state.update { it.copy(available = isOffered()) }
                    }
                }
        }
    }

    private suspend fun isOffered(): Boolean {
        offered?.let { return it }
        val client = api() ?: return false
        return try {
            client.sharingOffered().also { offered = it }
        } catch (e: SyncException) {
            // Offline or refused: no action now; asked again when the session syncs again.
            Log.w(TAG, "share link: could not ask the sync server whether it shares: ${e.message}")
            false
        } catch (e: SerializationException) {
            false
        }
    }

    /** Load the session's links, when the dialog opens. */
    fun load() {
        val id = current ?: return
        val client = api() ?: return
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            val error = attempt {
                val links = client.shares(id)
                _state.update { it.copy(links = links, loaded = true) }
            }
            _state.update { it.copy(loading = false, error = error) }
        }
    }

    /** Make a new link with these options, and send it. */
    fun create(includeAudio: Boolean, allowQuestions: Boolean) {
        val id = current ?: return
        val client = api() ?: return
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            val error = attempt {
                val link = client.createShare(id, includeAudio, allowQuestions)
                _state.update { it.copy(links = listOf(link) + it.links.filter { l -> l.id != link.id }) }
                sends.send(link.url)
            }
            _state.update { it.copy(busy = false, error = error) }
        }
    }

    /** Send an existing link again. */
    fun send(link: ShareLink) {
        viewModelScope.launch { sends.send(link.url) }
    }

    /** Revoke a link: whoever has it can no longer open the session. */
    fun revoke(link: ShareLink) {
        val client = api() ?: return
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            val error = attempt {
                client.revokeShare(link.id)
                _state.update { it.copy(links = it.links.filter { l -> l.id != link.id }) }
            }
            _state.update { it.copy(busy = false, error = error) }
        }
    }

    /** Forget the last error, when the dialog closes. */
    fun dismissError() {
        _state.update { it.copy(error = null) }
    }

    private suspend fun attempt(work: suspend () -> Unit): ShareLinkError? = try {
        work()
        null
    } catch (e: SyncException) {
        Log.w(TAG, "share link: ${e.message}")
        when {
            e.offline -> ShareLinkError.OFFLINE
            e.code == 404 -> ShareLinkError.NOT_ON_SERVER
            else -> ShareLinkError.FAILED
        }
    } catch (e: SerializationException) {
        Log.w(TAG, "share link: unexpected answer", e)
        ShareLinkError.FAILED
    }
}
