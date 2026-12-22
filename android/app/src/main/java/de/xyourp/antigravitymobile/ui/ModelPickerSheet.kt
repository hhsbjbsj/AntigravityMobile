package de.xyourp.antigravitymobile.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.xyourp.antigravitymobile.net.ModelCatalogItem
import kotlin.math.roundToInt

/** Default Antigravity 2.42+ catalog fallback when connected to an older bridge. */
private val DEFAULT_CATALOG = listOf(
    ModelCatalogItem(
        name = "Gemini Neon",
        family = "Gemini",
        efforts = listOf("Low", "Medium", "High", "Extra High"),
        defaultEffort = "High",
        isNew = true,
    ),
    ModelCatalogItem(
        name = "Gemini Carbon",
        family = "Gemini",
        efforts = listOf("Low", "Medium", "High"),
        defaultEffort = "Medium",
    ),
    ModelCatalogItem(
        name = "Gemini Helium",
        family = "Gemini",
        efforts = listOf("Low", "Medium", "High", "Extra High"),
        defaultEffort = "Medium",
        isNew = true,
    ),
    ModelCatalogItem(
        name = "Gemini Hydrogen",
        family = "Gemini",
        efforts = listOf("Low", "Medium", "High", "Extra High"),
        defaultEffort = "Medium",
    ),
    ModelCatalogItem(
        name = "Claude Opus 5.5",
        family = "Claude",
        efforts = listOf("Low", "Medium", "High"),
        defaultEffort = "Medium",
    ),
    ModelCatalogItem(
        name = "Claude Sonnet 5.5",
        family = "Claude",
        efforts = listOf("Low", "Medium", "High"),
        defaultEffort = "Medium",
    ),
    ModelCatalogItem(
        name = "Orchestrator",
        family = "Orchestrator",
        efforts = emptyList(),
        defaultEffort = "",
        isNew = true,
        isOrchestrator = true,
        subOptions = listOf("Gemini Neon Medium", "Gemini Carbon Medium", "Claude Opus 5.5 Medium"),
    ),
)

internal fun effortShortZh(effort: String?): String = when (effort?.trim()?.lowercase()) {
    "low" -> "低"
    "medium" -> "中"
    "high" -> "高"
    "extra high", "xhigh", "extra" -> "超高"
    else -> effort?.trim().orEmpty()
}

internal fun effortBadgeZh(effort: String?): String = when (effort?.trim()?.lowercase()) {
    "low" -> "低 · 极速响应"
    "medium" -> "中 · 均衡推荐"
    "high" -> "高 · 深度思考"
    "extra high", "xhigh", "extra" -> "超高 · 极限推理"
    else -> effort?.trim().orEmpty()
}

internal fun effortDescZh(effort: String?): String = when (effort?.trim()?.lowercase()) {
    "low" -> "思考开销最小、回复最快，适合日常问答与轻量修改"
    "medium" -> "速度与推理质量均衡，适合大多数日常编程任务"
    "high" -> "深入分析上下文与代码架构，适合复杂重构与疑难排错"
    "extra high", "xhigh", "extra" -> "启用最大思考预算，全力攻克高难度算法与系统级问题"
    else -> "滑动或点击刻度即可调节推理思考深度"
}

internal fun effortAccentColor(effort: String?): Color = when (effort?.trim()?.lowercase()) {
    "low" -> Color(0xFF0EA5E9)        // Sky / Fast
    "medium" -> Color(0xFF3B82F6)     // Blue / Balanced
    "high" -> Color(0xFF8B5CF6)       // Violet / Deep
    "extra high", "xhigh", "extra" -> Color(0xFFF59E0B) // Amber-Gold / Max
    else -> Color(0xFF6366F1)
}

internal fun effortLevelIndex(effort: String?): Int = when (effort?.trim()?.lowercase()) {
    "low" -> 1
    "medium" -> 2
    "high" -> 3
    "extra high", "xhigh", "extra" -> 4
    else -> 0
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(
    catalog: List<ModelCatalogItem>,
    models: List<String>,
    currentModel: String?,
    currentBaseModel: String?,
    currentEffort: String?,
    loading: Boolean,
    switching: Boolean = false,
    onRefresh: () -> Unit = {},
    onSelect: (model: String, effort: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val haptic = LocalHapticFeedback.current

    val effectiveCatalog = remember(catalog, models) {
        if (catalog.isNotEmpty()) catalog else DEFAULT_CATALOG
    }

    val initialBase = remember(currentBaseModel, currentModel, effectiveCatalog) {
        val candidate = currentBaseModel?.takeIf { it.isNotBlank() }
            ?: effectiveCatalog.firstOrNull { item ->
                currentModel?.startsWith(item.name, ignoreCase = true) == true
            }?.name
            ?: effectiveCatalog.firstOrNull()?.name
            ?: "Gemini Neon"
        effectiveCatalog.firstOrNull { it.name.equals(candidate, ignoreCase = true) }?.name ?: candidate
    }

    val initialItem = remember(initialBase, effectiveCatalog) {
        effectiveCatalog.firstOrNull { it.name.equals(initialBase, ignoreCase = true) }
            ?: effectiveCatalog.first()
    }

    val initialEffort = remember(currentEffort, initialItem) {
        if (initialItem.efforts.isNotEmpty()) {
            initialItem.efforts.firstOrNull { it.equals(currentEffort, ignoreCase = true) }
                ?: initialItem.defaultEffort.takeIf { it.isNotBlank() }
                ?: initialItem.efforts.getOrElse(initialItem.efforts.size / 2) { initialItem.efforts.first() }
        } else if (initialItem.isOrchestrator) {
            initialItem.subOptions.firstOrNull {
                !currentEffort.isNullOrBlank() && it.contains(currentEffort, ignoreCase = true)
            } ?: initialItem.subOptions.firstOrNull()
        } else {
            null
        }
    }

    var pickedBase by remember(initialBase) { mutableStateOf(initialBase) }
    var pickedEffort by remember(initialEffort) { mutableStateOf(initialEffort) }

    val pickedItem = effectiveCatalog.firstOrNull { it.name.equals(pickedBase, ignoreCase = true) }
        ?: effectiveCatalog.first()

    val validEfforts = pickedItem.efforts
    val currentEffortIdx = if (validEfforts.isNotEmpty()) {
        val exact = validEfforts.indexOfFirst { it.equals(pickedEffort, ignoreCase = true) }
        if (exact >= 0) exact else (validEfforts.size - 1).coerceAtMost(1)
    } else 0

    val activeEffort = if (validEfforts.isNotEmpty()) validEfforts[currentEffortIdx] else pickedEffort
    val accentColor by animateColorAsState(
        targetValue = effortAccentColor(activeEffort),
        label = "effort_accent",
    )

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
        ) {
            // Top Header
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "模型与推理强度",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (!currentModel.isNullOrBlank() && currentModel != "Unknown") {
                        Text(
                            "当前：$currentModel",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    IconButton(onClick = onRefresh) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = "刷新模型列表",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Section 1: GPT-style Reasoning Effort Slider Card
            if (validEfforts.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Filled.Psychology,
                                contentDescription = null,
                                tint = accentColor,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "推理强度",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = accentColor.copy(alpha = 0.16f),
                            ) {
                                Text(
                                    effortBadgeZh(activeEffort),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = accentColor,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }

                        Spacer(Modifier.height(6.dp))

                        // Tactile discrete GPT-style slider
                        Slider(
                            value = currentEffortIdx.toFloat(),
                            onValueChange = { raw ->
                                val snapped = raw.roundToInt().coerceIn(0, validEfforts.lastIndex)
                                val next = validEfforts[snapped]
                                if (!next.equals(pickedEffort, ignoreCase = true)) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    pickedEffort = next
                                }
                            },
                            valueRange = 0f..validEfforts.lastIndex.toFloat(),
                            steps = (validEfforts.size - 2).coerceAtLeast(0),
                            colors = SliderDefaults.colors(
                                thumbColor = accentColor,
                                activeTrackColor = accentColor,
                                inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant,
                                activeTickColor = Color.White.copy(alpha = 0.85f),
                                inactiveTickColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        // Clickable effort stop labels beneath slider
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            validEfforts.forEachIndexed { idx, eff ->
                                val isSel = idx == currentEffortIdx
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            pickedEffort = eff
                                        }
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        effortShortZh(eff),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isSel) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        eff,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        color = if (isSel) accentColor.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(8.dp))

                        Text(
                            effortDescZh(activeEffort),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else if (pickedItem.isOrchestrator && pickedItem.subOptions.isNotEmpty()) {
                // Orchestrator sub-model selector
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Tune, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "Orchestrator 主调度模型",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            pickedItem.subOptions.forEach { sub ->
                                val sel = sub.equals(pickedEffort, ignoreCase = true)
                                Surface(
                                    onClick = { pickedEffort = sub },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (sel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(
                                        1.dp,
                                        if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            sub,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (sel) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (sel) {
                                            Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Section 2: Model Selection List
            Text(
                "选择模型",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 6.dp, start = 2.dp),
            )

            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 310.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                effectiveCatalog.forEach { item ->
                    val isSelected = item.name.equals(pickedBase, ignoreCase = true)
                    val borderColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                    val bgColor = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.surface
                    }
                    Surface(
                        onClick = {
                            pickedBase = item.name
                            pickedEffort = if (item.efforts.isNotEmpty()) {
                                // Keep the current effort level if supported, else clamp to nearest supported stop
                                item.efforts.firstOrNull { it.equals(pickedEffort, ignoreCase = true) }
                                    ?: if (pickedEffort.equals("Extra High", ignoreCase = true) && item.efforts.contains("High")) {
                                        "High"
                                    } else {
                                        item.defaultEffort.takeIf { it.isNotBlank() } ?: item.efforts.first()
                                    }
                            } else if (item.isOrchestrator) {
                                item.subOptions.firstOrNull()
                            } else {
                                null
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = bgColor,
                        border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, borderColor),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Family dot badge
                            val familyColor = when {
                                item.family.equals("Claude", ignoreCase = true) -> Color(0xFFD97706)
                                item.isOrchestrator -> Color(0xFF10B981)
                                else -> Color(0xFF3B82F6)
                            }
                            Box(
                                Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(familyColor),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        item.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    )
                                    if (item.isNew) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.tertiaryContainer,
                                        ) {
                                            Text(
                                                "NEW",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                            )
                                        }
                                    }
                                }
                                val subtitle = when {
                                    item.efforts.isNotEmpty() -> "推理强度：${item.efforts.joinToString(" / ") { effortShortZh(it) }}"
                                    item.isOrchestrator -> "智能多模型协同调度"
                                    else -> item.family
                                }
                                Text(
                                    subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    Icons.Filled.Check,
                                    contentDescription = "已选中",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(Modifier.height(12.dp))

            // Section 3: Apply button
            val summaryText = when {
                validEfforts.isNotEmpty() -> "$pickedBase · ${effortShortZh(activeEffort)} ($activeEffort)"
                pickedItem.isOrchestrator && !activeEffort.isNullOrBlank() -> "Orchestrator · $activeEffort"
                else -> pickedBase
            }
            Button(
                onClick = { onSelect(pickedBase, activeEffort) },
                enabled = !switching,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                if (switching) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("正在切换…")
                } else {
                    Text(
                        "应用：$summaryText",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
