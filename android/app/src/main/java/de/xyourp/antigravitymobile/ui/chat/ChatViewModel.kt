package de.xyourp.antigravitymobile.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.xyourp.antigravitymobile.data.AppRepository
import de.xyourp.antigravitymobile.net.Artifact
import de.xyourp.antigravitymobile.net.Conversation
import de.xyourp.antigravitymobile.net.StructuredChat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

data class ChatState(
    val chat: StructuredChat = StructuredChat(),
    val conversations: List<Conversation> = emptyList(),
    val loading: Boolean = true,
    val switching: Boolean = false,
    val hydrating: Boolean = false,
    val sending: Boolean = false,
    val error: String? = null,
    /** Collapse the granular chain-of-thought step timeline by default; tap Brain icon to toggle all. */
    val hideCot: Boolean = true,
    val showConversations: Boolean = false,
    val openArtifact: Artifact? = null,
)

/**
 * Drives the native Chat tab. Polls the bridge's structured conversation model
 * (`/api/chat/structured`) and refreshes on `chat_update` socket events — no
 * WebView. All interactions (send, action buttons, prompt answers, conversation
 * switching, artifact navigation) go through the bridge's existing endpoints.
 */
class ChatViewModel(private val repo: AppRepository) : ViewModel() {

    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state.asStateFlow()

    @Volatile private var refreshing = false

    init {
        viewModelScope.launch { runCatching { repo.api.startChatStream() } }
        load(initial = true)
        loadConversations()
        repo.socket.events.onEach { msg ->
            if (msg.event == "chat_update" || msg.event == "history") load(initial = false)
        }.launchIn(viewModelScope)
        // Periodic fallback poll so we never get stuck on empty/stale UI if a WS event is missed.
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(3000)
                if (!_state.value.switching && !_state.value.hydrating) {
                    load(initial = false)
                }
            }
        }
    }

    fun load(initial: Boolean, allowEmptyReplace: Boolean = false) {
        if (refreshing) return
        refreshing = true
        viewModelScope.launch {
            if (initial) _state.value = _state.value.copy(loading = true)
            runCatching { repo.api.chatStructured() }
                .onSuccess { chat ->
                    val prev = _state.value.chat
                    val sameConv = prev.conversationId != null && prev.conversationId == chat.conversationId
                    // Never wipe an already-loaded conversation to empty on a transient background poll
                    val keepPrevious = !initial && !allowEmptyReplace &&
                        prev.messages.isNotEmpty() &&
                        (!chat.found || (chat.messages.isEmpty() && sameConv && chat.prompt == null))
                    val nextChat = if (keepPrevious) prev else chat
                    _state.value = _state.value.copy(
                        chat = nextChat,
                        loading = false,
                        error = if (nextChat.found) null else nextChat.error,
                        openArtifact = _state.value.openArtifact?.let { if (nextChat.artifact?.open == true) nextChat.artifact else null },
                    )
                }
                .onFailure { err ->
                    val hasExisting = _state.value.chat.messages.isNotEmpty()
                    _state.value = _state.value.copy(
                        loading = false,
                        error = if (hasExisting) null else (err.message ?: "加载对话失败"),
                    )
                }
            refreshing = false
        }
    }

    fun loadFullHistory() {
        if (_state.value.hydrating) return
        _state.value = _state.value.copy(hydrating = true)
        viewModelScope.launch {
            runCatching { repo.api.loadFullHistory() }
                .onSuccess { chat ->
                    if (chat.found && chat.messages.isNotEmpty()) {
                        _state.value = _state.value.copy(
                            chat = chat,
                            hydrating = false,
                            loading = false,
                            error = null,
                        )
                    } else {
                        _state.value = _state.value.copy(hydrating = false)
                    }
                }
                .onFailure {
                    _state.value = _state.value.copy(hydrating = false)
                }
        }
    }

    fun loadConversations() {
        viewModelScope.launch {
            runCatching { repo.api.chatConversations() }
                .onSuccess { _state.value = _state.value.copy(conversations = it.conversations) }
        }
    }

    fun send(text: String) {
        val msg = text.trim()
        if (msg.isEmpty()) return
        _state.value = _state.value.copy(sending = true)
        viewModelScope.launch {
            runCatching { repo.api.cdpInject(msg, submit = true) }
            _state.value = _state.value.copy(sending = false)
            kotlinx.coroutines.delay(400)
            load(initial = false)
        }
    }

    fun clickAction(xpath: String, label: String) {
        viewModelScope.launch {
            runCatching { repo.api.cdpClick(xpath, label) }
            kotlinx.coroutines.delay(400)
            load(initial = false)
        }
    }

    fun answerOption(optionXpath: String, submitXpath: String?) =
        answer { repo.api.answerPrompt("option", optionXpath = optionXpath, submitXpath = submitXpath) }

    fun answerOther(otherXpath: String, text: String, submitXpath: String?) =
        answer { repo.api.answerPrompt("other", otherXpath = otherXpath, text = text, submitXpath = submitXpath) }

    fun answerSkip(skipXpath: String) =
        answer { repo.api.answerPrompt("skip", skipXpath = skipXpath) }

    private fun answer(call: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching { call() }
            kotlinx.coroutines.delay(400)
            load(initial = false)
        }
    }

    fun toggleCot() { _state.value = _state.value.copy(hideCot = !_state.value.hideCot) }

    fun openConversations() { loadConversations(); _state.value = _state.value.copy(showConversations = true) }
    fun closeConversations() { _state.value = _state.value.copy(showConversations = false) }

    fun switchConversation(id: String) {
        _state.value = _state.value.copy(showConversations = false, switching = true, error = null)
        viewModelScope.launch {
            runCatching { repo.api.switchConversation(id) }
            // Retry a few times until the switched conversation hydrates cleanly
            var loaded = false
            for (delayMs in listOf(200L, 600L, 1000L)) {
                kotlinx.coroutines.delay(delayMs)
                val chat = runCatching { repo.api.chatStructured() }.getOrNull()
                if (chat != null && chat.found && (chat.messages.isNotEmpty() || chat.prompt != null)) {
                    _state.value = _state.value.copy(chat = chat, switching = false, loading = false, error = null)
                    loaded = true
                    break
                }
            }
            if (!loaded) {
                _state.value = _state.value.copy(switching = false)
                load(initial = false, allowEmptyReplace = true)
            }
            loadConversations()
        }
    }

    fun newConversation() {
        _state.value = _state.value.copy(showConversations = false, switching = true)
        viewModelScope.launch {
            runCatching { repo.api.newConversation() }
            kotlinx.coroutines.delay(500)
            _state.value = _state.value.copy(switching = false)
            load(initial = false, allowEmptyReplace = true)
            loadConversations()
        }
    }

    fun openArtifact(artifact: Artifact) { _state.value = _state.value.copy(openArtifact = artifact) }
    fun closeArtifact() { _state.value = _state.value.copy(openArtifact = null) }

    fun navArtifact(xpath: String) {
        viewModelScope.launch {
            runCatching { repo.api.cdpClick(xpath, "artifact-nav") }
            kotlinx.coroutines.delay(400)
            load(initial = false)
        }
    }
}
