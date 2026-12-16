package com.mirrorai.studio.ui

import android.app.Application
import android.net.Uri
import com.mirrorai.studio.relay.TestSender
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mirrorai.studio.MirrorApp
import com.mirrorai.studio.core.api.ApiException
import com.mirrorai.studio.core.api.Wedding
import com.mirrorai.studio.core.ingest.IngestItem
import com.mirrorai.studio.core.api.PublicKeyFinder
import com.mirrorai.studio.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Screen { SIGN_IN, WEDDINGS, RELAY, FRAMES, SETTINGS }

data class UiState(
    val screen: Screen,
    val busy: Boolean = false,
    val notice: String? = null,
    val weddings: List<Wedding> = emptyList(),
    val items: List<IngestItem> = emptyList(),
    val selected: Set<String> = emptySet(),
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MirrorApp
    private val _ui = MutableStateFlow(
        UiState(screen = when {
            app.prefs.session == null -> Screen.SIGN_IN
            app.prefs.weddingId == null -> Screen.WEDDINGS
            else -> Screen.RELAY
        }),
    )
    val ui: StateFlow<UiState> = _ui

    init {
        app.queue.observe { items -> _ui.update { it.copy(items = items.sortedByDescending { i -> i.receivedAtMs }) } }
        if (_ui.value.screen == Screen.WEDDINGS) loadWeddings()
    }

    val prefs get() = app.prefs

    fun go(screen: Screen) {
        _ui.update { it.copy(screen = screen, notice = null) }
        if (screen == Screen.WEDDINGS) loadWeddings()
    }

    fun signIn(email: String, password: String) = io {
        if (!prefs.supabaseUrl.startsWith("https://")) {
            _ui.update { it.copy(notice = "The server address in Server must start with https://") }; return@io
        }
        if (prefs.anonKey.isBlank()) {
            _ui.update { it.copy(notice = "Connecting to MirrorAI…") }
            val key = PublicKeyFinder().find(Prefs.MIRROR_SITE_URL, prefs.supabaseUrl)
            if (key == null) {
                _ui.update { it.copy(notice = "Couldn't reach MirrorAI. Check your internet and try again.") }
                return@io
            }
            prefs.foundKey = key
        }
        app.rebuildApi()
        val session = try {
            app.api.signIn(email.trim(), password)
        } catch (e: ApiException) {
            // The website's key may have changed; look it up again on the next try.
            if (e.message.contains("api key", true)) prefs.foundKey = null
            throw e
        }
        prefs.session = session
        val studio = app.api.ownStudio()
        if (studio == null) {
            _ui.update { it.copy(notice = "This account doesn't own a studio yet") }; return@io
        }
        prefs.studioId = studio.id
        go(Screen.WEDDINGS)
    }

    /** Sends phone photos through the relay over FTP, exactly like a camera would. */
    fun sendTestPhotos(uris: List<Uri>, relayRunning: Boolean) {
        if (uris.isEmpty()) return
        if (!relayRunning) { _ui.update { it.copy(notice = "Tap Start relay first, then send test photos") }; return }
        io {
            val sent = TestSender.send(getApplication(), uris, prefs.ftpPort, prefs.ftpUser, prefs.ftpPassword)
            _ui.update { it.copy(notice = if (sent == 1) "1 test photo sent through the relay" else "$sent test photos sent through the relay") }
        }
    }

    /** Receive-only mode: test the camera link before signing in. */
    fun continueWithoutAccount() {
        prefs.weddingName = "Camera test"
        _ui.update { it.copy(screen = Screen.RELAY) }
    }

    fun signOut() {
        prefs.session = null; prefs.studioId = null; prefs.weddingId = null; prefs.weddingName = null
        app.api.session = null
        go(Screen.SIGN_IN)
    }

    fun loadWeddings() = io {
        val studio = prefs.studioId ?: return@io
        val list = app.api.weddings(studio)
        app.api.session?.let { prefs.session = it }
        _ui.update { it.copy(weddings = list) }
    }

    fun chooseWedding(w: Wedding) {
        prefs.weddingId = w.id
        prefs.weddingName = w.coupleNames
        go(Screen.RELAY)
    }

    fun toggleSelect(id: String) = _ui.update {
        it.copy(selected = if (id in it.selected) it.selected - id else it.selected + id)
    }

    fun clearSelection() = _ui.update { it.copy(selected = emptySet()) }

    fun approveSelected() { app.queue.approve(_ui.value.selected); clearSelection() }
    fun holdSelected() { app.queue.hold(_ui.value.selected); clearSelection() }
    fun rejectSelected() { app.queue.reject(_ui.value.selected); clearSelection() }
    fun approveAllHeld() = app.queue.approve(_ui.value.items.filter { it.state.name == "HELD" }.map { it.id })
    fun retryBlocked() = app.queue.retryBlocked()

    fun saveServer(url: String, key: String) {
        prefs.supabaseUrl = url; prefs.anonKey = key; app.rebuildApi()
        _ui.update { it.copy(notice = "Saved") }
    }

    private fun io(block: suspend () -> Unit) {
        _ui.update { it.copy(busy = true, notice = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: ApiException) {
                val text = when {
                    e.status == 0 -> "No internet connection"
                    e.status == 400 && e.message.contains("credentials", true) -> "Email or password doesn't match"
                    else -> e.message.take(140)
                }
                _ui.update { it.copy(notice = text) }
            } catch (e: Exception) {
                _ui.update { it.copy(notice = e.message?.take(140) ?: "Something went wrong") }
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }
}
