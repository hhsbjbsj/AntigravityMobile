package de.xyourp.antigravitymobile.net

import kotlinx.serialization.Serializable

// Responses from the Antigravity Mobile bridge (port 5000). All optional fields are
// nullable so error/partial payloads deserialize cleanly (Json ignores unknown keys).

@Serializable
data class StatusResponse(
    val status: String? = null,
    val authEnabled: Boolean = false,
    val uptime: Double = 0.0,
)

@Serializable
data class CdpStatusResponse(
    val available: Boolean = false,
    val error: String? = null,
)

// Directory picker (GET /api/dirs). `path`/`parent` are null at the drive-root level.
@Serializable
data class DirEntry(val name: String, val path: String)

@Serializable
data class DirListing(
    val path: String? = null,
    val parent: String? = null,
    val dirs: List<DirEntry> = emptyList(),
)

@Serializable
data class ChatSnapshot(
    val html: String? = null,
    val css: String? = null,
    val bodyBg: String? = null,
    val bodyColor: String? = null,
    val error: String? = null,
)

@Serializable
data class ModelCatalogItem(
    val name: String = "",
    val family: String = "",
    val efforts: List<String> = emptyList(),
    val defaultEffort: String = "",
    val isNew: Boolean = false,
    val isOrchestrator: Boolean = false,
    val subOptions: List<String> = emptyList(),
)

@Serializable
data class ModelsResponse(
    val models: List<String> = emptyList(),
    val catalog: List<ModelCatalogItem> = emptyList(),
    val currentModel: String? = null,
    val currentBaseModel: String? = null,
    val currentEffort: String? = null,
    val currentMode: String? = null,
    val error: String? = null,
)

@Serializable
data class SetModelResponse(
    val success: Boolean = false,
    val selected: String? = null,
    val baseModel: String? = null,
    val effort: String? = null,
    val error: String? = null,
)

@Serializable
data class ButtonInfo(
    val text: String? = null,
)

@Serializable
data class ApprovalsResponse(
    val pending: Boolean = false,
    val count: Int = 0,
    val approveButton: ButtonInfo? = null,
    val rejectButton: ButtonInfo? = null,
    val error: String? = null,
)

@Serializable
data class RespondResponse(
    val success: Boolean = false,
    val action: String? = null,
    val error: String? = null,
)

@Serializable
data class WorkspaceResponse(
    val workspace: String? = null,
    val targetWorkspace: String? = null,
    val projectName: String? = null,
)

@Serializable
data class FileItem(
    val name: String,
    val path: String,
    val isDirectory: Boolean = false,
    val size: Long? = null,
    val modified: String? = null,
    val extension: String? = null,
)

@Serializable
data class FileListResponse(
    val path: String? = null,
    val parent: String? = null,
    val items: List<FileItem> = emptyList(),
    val isRoot: Boolean = false,
    val workspaceRoot: String? = null,
    val error: String? = null,
)

@Serializable
data class FileContentResponse(
    val path: String? = null,
    val name: String? = null,
    val extension: String? = null,
    val size: Long? = null,
    val content: String? = null,
    val error: String? = null,
)

@Serializable
data class ScreenshotItem(
    val filename: String,
    val size: Long = 0,
    val timestamp: String? = null,
    val url: String? = null,
)

@Serializable
data class ScreenshotsResponse(
    val screenshots: List<ScreenshotItem> = emptyList(),
    val error: String? = null,
)

@Serializable
data class CommandResponse(
    val success: Boolean = false,
    val error: String? = null,
)

// --- CDP source (which Antigravity app the bridge mirrors) ---

@Serializable
data class CdpSource(
    val id: String,           // "app" (Antigravity 2.0) or "ide"
    val name: String = "",
    val port: Int = 0,
    val available: Boolean = false,
)

@Serializable
data class CdpSourcesResponse(
    val sources: List<CdpSource> = emptyList(),
    val preference: String = "auto",
    val activePort: Int? = null,
)

// --- Repositories ---

@Serializable
data class Repo(
    val path: String,
    val name: String = "",
    val exists: Boolean = true,
    val isRepo: Boolean = false,
)

@Serializable
data class ReposResponse(
    val repos: List<Repo> = emptyList(),
    val current: String? = null,
    val currentName: String? = null,
)

// --- Git ---

@Serializable
data class GitFile(
    val path: String,
    val x: String = ".",   // staged (index) status code
    val y: String = ".",   // worktree status code
    val type: String = "modified",
    val orig: String? = null,
)

@Serializable
data class GitStatus(
    val isRepo: Boolean = false,
    val root: String? = null,
    val branch: String? = null,
    val upstream: String? = null,
    val ahead: Int = 0,
    val behind: Int = 0,
    val remoteUrl: String? = null,
    val files: List<GitFile> = emptyList(),
    val error: String? = null,
)

@Serializable
data class GitDiff(
    val file: String? = null,
    val hash: String? = null,
    val staged: Boolean = false,
    val diff: String? = null,
    val error: String? = null,
)

@Serializable
data class GitCommit(
    val hash: String = "",
    val shortHash: String = "",
    val subject: String = "",
    val timeAgo: String = "",
    val author: String = "",
)

@Serializable
data class GitLogResponse(
    val commits: List<GitCommit> = emptyList(),
    val error: String? = null,
)

@Serializable
data class GitBranches(
    val current: String? = null,
    val branches: List<String> = emptyList(),
    val error: String? = null,
)

@Serializable
data class GitActionResponse(
    val success: Boolean = false,
    val output: String? = null,
    val error: String? = null,
)

// ---- Structured chat (GET /api/chat/structured) — native chat renderer ----

@Serializable
data class ActivityStep(val kind: String = "step", val text: String = "")

@Serializable
data class StepPlanItem(val title: String = "", val status: String = "pending")

@Serializable
data class TimerInfo(val durationSec: Int = 0, val endAtMs: Long = 0L)

@Serializable
data class ActionButton(val label: String = "", val xpath: String = "", val kind: String = "")

@Serializable
data class ChangeSummary(val summary: String = "", val add: String? = null, val del: String? = null)

@Serializable
data class StructuredMessage(
    val role: String = "agent",            // "user" | "agent"
    val text: String = "",                 // whitelisted HTML for agent prose
    val images: List<String> = emptyList(), // relative or absolute URLs for uploaded images
    val working: Boolean = false,
    val worked: String = "",
    val focus: String = "",
    val steps: List<StepPlanItem> = emptyList(),
    val timer: TimerInfo? = null,
    val runningTasks: Int = 0,
    val activity: List<ActivityStep> = emptyList(),
    val changes: ChangeSummary? = null,
    val actions: List<ActionButton> = emptyList(),
)

@Serializable
data class PromptOption(val label: String = "", val xpath: String = "")

@Serializable
data class AskPrompt(
    val type: String = "choice",
    val question: String = "",
    val options: List<PromptOption> = emptyList(),
    val otherXpath: String? = null,
    val submitXpath: String? = null,
    val skipXpath: String? = null,
)

@Serializable
data class Artifact(
    val open: Boolean = false,
    val title: String = "",
    val html: String = "",
    val prevXpath: String? = null,
    val nextXpath: String? = null,
)

@Serializable
data class StructuredChat(
    val found: Boolean = false,
    val version: String = "",
    val conversationId: String? = null,
    val title: String = "",
    val model: String = "",
    val messages: List<StructuredMessage> = emptyList(),
    val hasEarlier: Boolean = false,
    val hydrated: Boolean = false,
    val prompt: AskPrompt? = null,
    val artifact: Artifact? = null,
    val error: String? = null,
)

@Serializable
data class Conversation(val id: String = "", val title: String = "", val active: Boolean = false)

@Serializable
data class ConversationsResponse(
    val found: Boolean = false,
    val conversations: List<Conversation> = emptyList(),
)

@Serializable
data class ActionResult(val success: Boolean = false, val error: String? = null)

// ---- Model usage / quota (GET /api/quota) ----

@Serializable
data class QuotaModelInfo(
    val id: String = "",
    val name: String = "",
    val remainingPercent: Int = 100,
    val usedPercent: Int? = null,   // server may send it; otherwise derived as 100 - remaining
    val resetIn: String? = null,
    val status: String = "healthy",
)

@Serializable
data class QuotaResponse(
    val available: Boolean = false,
    val error: String? = null,
    val models: List<QuotaModelInfo> = emptyList(),
)

// ---- Antigrative-Dashboard style telemetry (GET /api/dashboard) ----

@Serializable
data class CurrentConvMetrics(
    val conversationId: String = "",
    val model: String = "",
    val turns: Int = 0,
    val toolCalls: Int = 0,
    val tps: Double = 0.0,
    val lastTps: Double = 0.0,
    val inputTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val totalTokens: Long = 0L,
    val cacheHitRate: Double = 0.0,
    val contextUsed: Long = 0L,
    val contextLimit: Long = 1_000_000L,
    val contextPercent: Double = 0.0,
    val estimatedCostUsd: Double = 0.0,
)

@Serializable
data class DashboardOverview(
    val totalTokens: Long = 0L,
    val inputTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cacheHitRate: Double = 0.0,
    val totalCostUsd: Double = 0.0,
    val weeklyTokens: Long = 0L,
    val weeklyCostUsd: Double = 0.0,
    val todayTokens: Long = 0L,
    val todayCostUsd: Double = 0.0,
    val conversationCount: Int = 0,
    val turnCount: Int = 0,
)

@Serializable
data class HeatmapDay(
    val date: String = "",
    val tokens: Long = 0L,
    val costUsd: Double = 0.0,
    val level: Int = 0,
)

@Serializable
data class IcebergDay(
    val date: String = "",
    val label: String = "",
    val newTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
)

@Serializable
data class PunchHour(
    val hour: Int = 0,
    val tokens: Long = 0L,
    val turns: Int = 0,
    val intensity: Double = 0.0,
)

@Serializable
data class DashboardModelRow(
    val name: String = "",
    val family: String = "",
    val inputTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val totalTokens: Long = 0L,
    val cacheHitRate: Double = 0.0,
    val costUsd: Double = 0.0,
    val turns: Int = 0,
)

@Serializable
data class QuotaBucketPace(
    val name: String = "",
    val remainingPercent: Int = 100,
    val usedPercent: Int = 0,
    val resetIn: String? = null,
    val tier: String = "green",
    val pace: String = "充裕",
)

@Serializable
data class DashboardResponse(
    val updatedAt: String? = null,
    val current: CurrentConvMetrics? = null,
    val overview: DashboardOverview = DashboardOverview(),
    val heatmap: List<HeatmapDay> = emptyList(),
    val iceberg: List<IcebergDay> = emptyList(),
    val punchCard: List<PunchHour> = emptyList(),
    val models: List<DashboardModelRow> = emptyList(),
    val quotaAvailable: Boolean = false,
    val quotaError: String? = null,
    val quotaPlan: String? = null,
    val quotaBuckets: List<QuotaBucketPace> = emptyList(),
)

/** One file to upload (in-memory). Not serialized — sent as multipart. */
class UploadPart(val name: String, val mime: String?, val bytes: ByteArray)

@Serializable
data class MonitorInfo(
    val index: Int = 0,
    val name: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val x: Int = 0,
    val y: Int = 0,
    val primary: Boolean = false,
)

@Serializable
data class MonitorsResponse(
    val connected: Boolean = false,
    val elevated: Boolean? = null,
    val keepAwake: Boolean? = null,
    val cursorFree: Boolean? = null,
    val detectedGame: String? = null,
    val helperVersion: String? = null,
    val encoder: String? = null,
    val authorized: Boolean? = null,
    val platform: String? = null,
    val activeMonitor: Int = 0,
    val monitors: List<MonitorInfo> = emptyList(),
    val success: Boolean = true,
    val error: String? = null,
)

@Serializable
data class KeepAwakeResponse(
    val success: Boolean = false,
    val keepAwake: Boolean = true,
    val error: String? = null,
)

@Serializable
data class PowerStatusResponse(
    val mac: String? = null,
    val platform: String = "",
    val scheduledShutdownAt: Long? = null,
    val autoStart: Boolean? = null,
)

@Serializable
data class PowerActionResponse(
    val success: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    val scheduledShutdownAt: Long? = null,
    val autoStart: Boolean? = null,
)

@Serializable
data class ClipboardResponse(val text: String = "", val error: String? = null)

@Serializable
data class UploadResponse(
    val success: Boolean = false,
    val saved: List<String> = emptyList(),
    val error: String? = null,
)
