package io.github.ensarhamzic.breeze.ui.add

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.ensarhamzic.breeze.data.db.PlaylistKind
import io.github.ensarhamzic.breeze.data.playlist.PlaylistRepository
import io.github.ensarhamzic.breeze.data.playlist.SecretLostException
import io.github.ensarhamzic.breeze.data.playlist.Source
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.data.xtream.LoadException
import io.github.ensarhamzic.breeze.data.xtream.XtreamLogin
import io.github.ensarhamzic.breeze.data.xtream.loginInLink
import io.github.ensarhamzic.breeze.data.xtream.webAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Why the form is finished. */
enum class FormResult {
    ADDED,
    SAVED,

    /** The playlist to edit does not exist any more. */
    GONE,
}

data class FormState(
    val editing: Boolean = false,
    /** The playlist to edit is still being read, so there is nothing to show. */
    val loading: Boolean = false,
    val kind: PlaylistKind = PlaylistKind.XTREAM,
    val name: String = "",
    val server: String = "",
    val username: String = "",
    val password: String = "",
    val link: String = "",
    /** The saved login could not be read. */
    val loginLost: Boolean = false,
    val checking: Boolean = false,
    val error: LoadError? = null,
    val result: FormResult? = null,
) {
    private val address: String get() = if (kind == PlaylistKind.XTREAM) server else link

    val canSubmit: Boolean
        get() = !loading && !checking && address.isNotBlank() &&
            (kind == PlaylistKind.M3U || (username.isNotBlank() && password.isNotBlank()))

    /** Not while the start of https:// is being typed, because without a scheme http is used. */
    val unencrypted: Boolean
        get() = !"https://".startsWith(address.trim(), ignoreCase = true) && webAddress(address)?.isHttps == false

    val wrongLogin: Boolean get() = kind == PlaylistKind.XTREAM && error == LoadError.BAD_LOGIN

    fun source(): Source = when (kind) {
        PlaylistKind.XTREAM -> Source.Xtream(XtreamLogin(server, username.trim(), password))
        PlaylistKind.M3U -> Source.M3u(link)
    }

    fun nameOrHost(): String = name.trim().ifEmpty {
        webAddress(address)?.host ?: throw LoadException(LoadError.UNREACHABLE)
    }

    /** The fields hold the login. */
    override fun toString() = "FormState($kind, checking=$checking, error=$error, result=$result, fields hidden)"
}

/**
 * The form for adding a playlist, or with [editId] for editing one. The input is only here, never in
 * saved state, because Android writes that to disk. [load] starts loading a playlist in the
 * background.
 */
class AddPlaylistViewModel(
    private val playlists: PlaylistRepository,
    private val load: (playlistId: Long) -> Unit,
    private val editId: Long? = null,
) : ViewModel() {
    var state by mutableStateOf(FormState(editing = editId != null, loading = editId != null))
        private set

    private var check: Job? = null

    init {
        if (editId != null) viewModelScope.launch { state = saved(editId) }
    }

    fun setKind(kind: PlaylistKind) = change { copy(kind = kind) }

    fun setName(text: String) = change { copy(name = text.oneLine()) }

    /** Takes a pasted link of an Xtream server apart. */
    fun setServer(text: String) {
        val pasted = insertedLength(state.server, text) > 1
        change { copy(server = text.oneLine()).run { if (pasted) withLoginFromLink() else this } }
    }

    /** A link that was typed by hand is complete only now. */
    fun serverLeft() {
        if (state.username.isEmpty() && state.password.isEmpty()) change { withLoginFromLink() }
    }

    fun setUsername(text: String) = change { copy(username = text.oneLine()) }

    fun setPassword(text: String) = change { copy(password = text.oneLine()) }

    fun setLink(text: String) = change { copy(link = text.oneLine()) }

    /** Checks the input and saves it. Does nothing while a check is running or a field is missing. */
    fun submit() {
        val form = state
        if (!form.canSubmit) return
        val previous = check
        state = form.copy(checking = true, error = null)
        check = viewModelScope.launch {
            // A cancelled check can hold its connection a little longer, or turn out to have saved.
            previous?.join()
            if (state.result != null) return@launch
            val error = try {
                state = state.copy(result = save(form))
                return@launch
            } catch (e: CancellationException) {
                throw e
            } catch (e: LoadException) {
                e.error
            } catch (e: Exception) {
                // Checking throws only LoadException, so it was the database or the keystore.
                LoadError.STORAGE
            }
            currentCoroutineContext().ensureActive()
            state = state.copy(checking = false, error = error)
        }
    }

    /** Stops a running check. Nothing is saved, unless it was already being written. */
    fun cancel() {
        check?.cancel()
        state = state.copy(checking = false)
    }

    private suspend fun save(form: FormState): FormResult {
        val name = form.nameOrHost()
        if (editId == null) {
            load(playlists.add(name, form.source()))
            return FormResult.ADDED
        }
        if (playlists.playlists.first().none { it.id == editId }) return FormResult.GONE
        if (playlists.edit(editId, name, form.source())) load(editId)
        return FormResult.SAVED
    }

    private suspend fun saved(id: Long): FormState {
        val playlist = playlists.playlists.first().firstOrNull { it.id == id }
            ?: return state.copy(result = FormResult.GONE)
        val form = state.copy(loading = false, kind = playlist.kind, name = playlist.name)
        return try {
            when (val source = playlists.source(playlist)) {
                is Source.Xtream -> form.copy(
                    server = source.login.server,
                    username = source.login.username,
                    password = source.login.password,
                )
                is Source.M3u -> form.copy(link = source.url)
            }
        } catch (e: SecretLostException) {
            form.copy(loginLost = true)
        }
    }

    /** The error is about the old input, so it goes when that changes. */
    private fun change(change: FormState.() -> FormState) {
        if (state.loading || state.checking) return
        val changed = state.change()
        if (changed != state) state = changed.copy(error = null)
    }
}

private fun FormState.withLoginFromLink(): FormState {
    val login = loginInLink(server) ?: return this
    return copy(server = login.server, username = login.username, password = login.password)
}

/** A copied text can end in a line break, which would not be seen in the field. */
private fun String.oneLine() = filterNot { it == '\n' || it == '\r' }

/** How many characters were put in at one place to get from [old] to [new]. */
private fun insertedLength(old: String, new: String): Int {
    val start = old.commonPrefixWith(new).length
    val end = old.substring(start).commonSuffixWith(new.substring(start)).length
    return new.length - start - end
}
