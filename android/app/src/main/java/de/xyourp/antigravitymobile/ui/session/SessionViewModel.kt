package de.xyourp.antigravitymobile.ui.session

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.xyourp.antigravitymobile.data.AppRepository
import de.xyourp.antigravitymobile.net.ApprovalsResponse
import de.xyourp.antigravitymobile.net.CdpSource
import de.xyourp.antigravitymobile.net.DashboardResponse
import de.xyourp.antigravitymobile.net.ModelCatalogItem
import de.xyourp.antigravitymobile.net.QuotaResponse
import de.xyourp.antigravitymobile.net.Repo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

enum class AgentStatus(val label: String) {
    Running("运行中"),
    Idle("空闲"),
    Waiting("等待输入"),
    Offline("离线"),
}

data class SessionState(
    val workspaceName: String? = null,
    val models: List<String> = emptyList(),
    val modelCatalog: List<ModelCatalogItem> = emptyList(),
    val currentModel: String? = null,
    val currentBaseModel: String? = null,
    val currentEffort: String? = null,
    val currentMode: String? = null,
    val modelsLoading: Boolean = false,
    val modelSwitching: Boolean = false,
    val agentStatus: AgentStatus = AgentStatus.Idle,
    val pendingApproval: ApprovalsResponse? = null,
    val respondingApproval: Boolean = false,
    val repos: List<Repo> = emptyList(),
    val currentRepoPath: String? = null,
    val sources: List<CdpSource> = emptyList(),
    val sourcePreference: String = "auto",
    val quota: QuotaResponse? = null,
    val quotaLoading: Boolean = false,
    val dashboard: DashboardResponse? = null,
    val dashboardLoading: Boolean = false,
)

/**
 * Session-scoped state shared by the top bar (workspace + model chip), the model
 * picker, and the chat approval bar. Derives agent status from the approvals
 * endpoint plus recent chat activity (the bridge exposes no explicit run flag).
 */
class SessionViewModel(private val repo: AppRepository) : ViewModel() {

    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    /** One-shot user-facing messages (clipboard sync etc.) shown as snackbars. */
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    @Volatile private var lastChatActivityMs: Long = 0L
    @Volatile private var lastDashboardRefreshMs: Long = 0L
    @Volatile private var screenActive: Boolean = false

    init {
        loadWorkspace()
        loadModels()
        loadRepos()
        loadSources()
        loadDashboard()
        observeSocket()
        pollAgentStatus()
        // Apply the persisted model choice as a fallback display value.
        repo.selectedModel.onEach { saved ->
            if (saved != null && _state.value.currentModel == null) {
                _state.value = _state.value.copy(currentModel = saved)
            }
        }.launchIn(viewModelScope)
    }

    fun noteChatActivity() {
        lastChatActivityMs = System.currentTimeMillis()
    }

    /**
     * The live Screen tab runs a screencast that holds the bridge's single CDP slot, so
     * approval polling can't run then (it would fail and block live frames). Pause it
     * while the Screen tab is active and show a neutral status.
     */
    fun setScreenActive(active: Boolean) {
        screenActive = active
        if (active) _state.value = _state.value.copy(agentStatus = AgentStatus.Idle, pendingApproval = null)
    }

    private fun observeSocket() {
        repo.socket.events.onEach { msg ->
            when (msg.event) {
                "chat_update", "mobile_command" -> {
                    noteChatActivity()
                    val now = System.currentTimeMillis()
                    if (now - lastDashboardRefreshMs > 12_000L) {
                        lastDashboardRefreshMs = now
                        loadDashboard()
                    }
                }
                "model_changed" -> loadModels()
                "approval_responded" -> {
                    _state.value = _state.value.copy(pendingApproval = null)
                    refreshApprovals()
                }
                "workspace_changed" -> { loadWorkspace(); loadRepos() }
                "source_changed" -> { loadSources(); loadModels(); loadWorkspace() }
            }
        }.launchIn(viewModelScope)
    }

    /** Send the phone's clipboard text to the PC clipboard. */
    fun pushClipboard(context: Context) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        if (text.isNullOrEmpty()) { _messages.tryEmit("手机剪贴板为空"); return }
        viewModelScope.launch {
            val ok = runCatching { repo.api.setClipboard(text) }.getOrNull()?.success == true
            _messages.tryEmit(if (ok) "已发送到电脑剪贴板" else "无法连接到电脑")
        }
    }

    /** Copy the PC's clipboard text into the phone's clipboard. */
    fun pullClipboard(context: Context) {
        viewModelScope.launch {
            val text = runCatching { repo.api.getClipboard() }.getOrNull()?.text
            if (text.isNullOrEmpty()) { _messages.tryEmit("电脑剪贴板为空"); return@launch }
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Antigravity", text))
            _messages.tryEmit("已将电脑剪贴板复制到手机")
        }
    }

    /** Fetch model usage/quota (for the Usage sheet). Keeps last valid quota on transient failure. */
    fun loadQuota(force: Boolean = false) {
        _state.value = _state.value.copy(quotaLoading = true)
        viewModelScope.launch {
            runCatching { repo.api.quota(force) }
                .onSuccess { fresh ->
                    val prev = _state.value.quota
                    val effective = if (!fresh.available && prev?.available == true && prev.models.isNotEmpty()) prev else fresh
                    _state.value = _state.value.copy(quota = effective, quotaLoading = false)
                }
                .onFailure {
                    val prev = _state.value.quota
                    val effective = if (prev?.available == true && prev.models.isNotEmpty()) prev
                    else QuotaResponse(available = false, error = it.message ?: "获取用量失败")
                    _state.value = _state.value.copy(quota = effective, quotaLoading = false)
                }
        }
    }

    fun loadDashboard(conversationId: String? = null, force: Boolean = false) {
        _state.value = _state.value.copy(dashboardLoading = true)
        viewModelScope.launch {
            runCatching { repo.api.dashboard(conversationId, force) }
                .onSuccess { d ->
                    lastDashboardRefreshMs = System.currentTimeMillis()
                    _state.value = _state.value.copy(dashboard = d, dashboardLoading = false)
                }
                .onFailure {
                    _state.value = _state.value.copy(dashboardLoading = false)
                }
        }
    }

    fun loadSources() {
        viewModelScope.launch {
            runCatching { repo.api.cdpSources() }.onSuccess { r ->
                _state.value = _state.value.copy(sources = r.sources, sourcePreference = r.preference)
            }
        }
    }

    /** Switch which Antigravity app the bridge mirrors: "auto" | "app" | "ide". */
    fun setSource(target: String) {
        _state.value = _state.value.copy(sourcePreference = target) // optimistic
        viewModelScope.launch {
            runCatching { repo.api.setCdpTarget(target) }.onSuccess { r ->
                _state.value = _state.value.copy(sources = r.sources, sourcePreference = r.preference)
            }
            loadModels(); loadWorkspace()
        }
    }

    fun loadRepos() {
        viewModelScope.launch {
            runCatching { repo.api.repos() }.onSuccess { r ->
                _state.value = _state.value.copy(repos = r.repos, currentRepoPath = r.current)
            }
        }
    }

    /** Open [path] in the Antigravity IDE (new window, CDP enabled). */
    fun openIde(path: String) {
        viewModelScope.launch {
            runCatching { repo.api.launchIde(path) }
            // Give the IDE a moment to come up, then refresh source availability.
            kotlinx.coroutines.delay(2500)
            loadSources()
        }
    }

    /** Start a new 2.0 conversation in project [path] (new app window, CDP enabled). */
    fun newConversation(path: String) {
        viewModelScope.launch {
            runCatching { repo.api.launchConversation(path) }
            kotlinx.coroutines.delay(2500)
            loadSources()
        }
    }

    /** Add a repo by path and immediately switch to it. */
    fun addAndSelectRepo(path: String) {
        val p = path.trim()
        if (p.isEmpty()) return
        viewModelScope.launch {
            runCatching { repo.api.selectRepo(p) }
            loadRepos()
            loadWorkspace()
        }
    }

    fun selectRepo(path: String) {
        viewModelScope.launch {
            runCatching { repo.api.selectRepo(path) }
            loadRepos()
            loadWorkspace()
        }
    }

    fun removeRepo(path: String) {
        viewModelScope.launch {
            runCatching { repo.api.removeRepo(path) }
            loadRepos()
        }
    }

    fun loadWorkspace() {
        viewModelScope.launch {
            runCatching { repo.api.workspace() }.onSuccess {
                _state.value = _state.value.copy(workspaceName = it.projectName ?: it.workspace)
            }
        }
    }

    fun loadModels() {
        viewModelScope.launch {
            _state.value = _state.value.copy(modelsLoading = true)
            runCatching { repo.api.models() }
                .onSuccess { r ->
                    val rawCurrent = r.currentModel
                        ?.replace(Regex("\\.\\s*Applies to.*$", RegexOption.IGNORE_CASE), "")
                        ?.trim()
                        ?.takeIf { it.isNotBlank() && it != "Unknown" }
                        ?: _state.value.currentModel
                    val (fallbackBase, fallbackEffort) = parseModelLabel(rawCurrent)
                    _state.value = _state.value.copy(
                        models = r.models,
                        modelCatalog = if (r.catalog.isNotEmpty()) r.catalog else _state.value.modelCatalog,
                        currentModel = rawCurrent,
                        currentBaseModel = r.currentBaseModel?.takeIf { it.isNotBlank() } ?: fallbackBase ?: _state.value.currentBaseModel,
                        currentEffort = r.currentEffort?.takeIf { it.isNotBlank() } ?: fallbackEffort ?: _state.value.currentEffort,
                        currentMode = r.currentMode?.takeIf { it != "Unknown" } ?: _state.value.currentMode,
                        modelsLoading = false,
                    )
                }
                .onFailure { _state.value = _state.value.copy(modelsLoading = false) }
        }
    }

    fun selectModel(model: String, effort: String? = null) {
        val cleanEffort = effort?.takeIf { it.isNotBlank() }
        val display = if (cleanEffort != null && !model.equals("Orchestrator", ignoreCase = true)) {
            "$model $cleanEffort"
        } else if (cleanEffort != null) {
            "Orchestrator ($cleanEffort)"
        } else {
            model
        }
        // Optimistic update + persist.
        _state.value = _state.value.copy(
            currentModel = display,
            currentBaseModel = model,
            currentEffort = cleanEffort,
            modelSwitching = true,
        )
        viewModelScope.launch {
            repo.saveSelectedModel(display)
            runCatching { repo.api.setModel(model, cleanEffort) }
                .onSuccess { res ->
                    if (res.success) {
                        val sel = res.selected?.takeIf { it.isNotBlank() } ?: display
                        val (pb, pe) = parseModelLabel(sel)
                        val finalBase = res.baseModel?.takeIf { it.isNotBlank() } ?: pb ?: model
                        val finalEffort = res.effort?.takeIf { it.isNotBlank() } ?: pe ?: cleanEffort
                        _state.value = _state.value.copy(
                            currentModel = sel,
                            currentBaseModel = finalBase,
                            currentEffort = finalEffort,
                            modelSwitching = false,
                        )
                        val effortLabel = when (finalEffort?.lowercase()) {
                            "low" -> "低"
                            "medium" -> "中"
                            "high" -> "高"
                            "extra high", "xhigh", "extra" -> "超高"
                            else -> finalEffort
                        }
                        val toast = if (!effortLabel.isNullOrBlank()) "已切换至 $finalBase · $effortLabel" else "已切换至 $finalBase"
                        _messages.tryEmit(toast)
                    } else {
                        _state.value = _state.value.copy(modelSwitching = false)
                        _messages.tryEmit("切换模型失败：${res.error ?: "请确认 Antigravity 窗口已打开"}")
                        loadModels()
                    }
                }
                .onFailure {
                    _state.value = _state.value.copy(modelSwitching = false)
                    _messages.tryEmit("切换模型失败，请检查网络连接")
                    loadModels()
                }
        }
    }

    private fun parseModelLabel(raw: String?): Pair<String?, String?> {
        if (raw.isNullOrBlank()) return null to null
        val clean = raw.replace(Regex("\\.\\s*Applies to.*$", RegexOption.IGNORE_CASE), "").trim()
        if (clean.startsWith("Orchestrator", ignoreCase = true)) {
            val sub = clean.removePrefix("Orchestrator").trim().trim('(', ')', '-', ':', '·').trim()
            return "Orchestrator" to sub.ifBlank { null }
        }
        val tail = Regex("^(.*?)\\s+(Extra\\s+High|XHigh|High|Medium|Low)$", RegexOption.IGNORE_CASE).find(clean)
        if (tail != null) {
            val eff = when (tail.groupValues[2].lowercase().replace(Regex("\\s+"), " ")) {
                "extra high", "xhigh" -> "Extra High"
                "high" -> "High"
                "medium" -> "Medium"
                "low" -> "Low"
                else -> tail.groupValues[2]
            }
            return tail.groupValues[1].trim() to eff
        }
        val paren = Regex("^(.*?)\\s*\\((Extra\\s+High|Extra|XHigh|High|Medium|Low)\\)$", RegexOption.IGNORE_CASE).find(clean)
        if (paren != null) {
            val eff = when (paren.groupValues[2].lowercase().replace(Regex("\\s+"), " ")) {
                "extra high", "extra", "xhigh" -> "Extra High"
                "high" -> "High"
                "medium" -> "Medium"
                "low" -> "Low"
                else -> paren.groupValues[2]
            }
            return paren.groupValues[1].trim() to eff
        }
        return clean to null
    }

    private fun pollAgentStatus() {
        viewModelScope.launch {
            while (true) {
                if (!screenActive) refreshApprovals()
                delay(3000)
            }
        }
    }

    fun refreshApprovals() {
        viewModelScope.launch {
            runCatching { repo.api.approvals() }
                .onSuccess { a ->
                    val pending = if (a.pending) a else null
                    val recentChat = System.currentTimeMillis() - lastChatActivityMs < 6000
                    val status = when {
                        a.pending -> AgentStatus.Waiting
                        recentChat -> AgentStatus.Running
                        else -> AgentStatus.Idle
                    }
                    _state.value = _state.value.copy(pendingApproval = pending, agentStatus = status)
                }
                .onFailure {
                    _state.value = _state.value.copy(agentStatus = AgentStatus.Offline)
                }
        }
    }

    fun respondApproval(action: String) {
        _state.value = _state.value.copy(respondingApproval = true)
        viewModelScope.launch {
            runCatching { repo.api.respondApproval(action) }
            _state.value = _state.value.copy(respondingApproval = false, pendingApproval = null)
            refreshApprovals()
        }
    }
}
