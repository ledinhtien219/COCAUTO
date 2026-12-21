package com.cocauto.helper.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Diamond
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cocauto.helper.engine.GemQuestPlanner
import com.cocauto.helper.model.BotConfig
import com.cocauto.helper.model.BotRunMode
import com.cocauto.helper.model.BotRunStatus
import com.cocauto.helper.model.BotRuntimeSnapshot
import com.cocauto.helper.model.GemQuestActionType
import com.cocauto.helper.model.GemQuestItem
import com.cocauto.helper.model.GemQuestSource
import com.cocauto.helper.model.QuestPriorityMode
import com.cocauto.helper.ui.components.ExpandableSectionCard
import com.cocauto.helper.ui.components.IntNumberField
import com.cocauto.helper.ui.components.LongNumberField
import com.cocauto.helper.ui.components.SectionCard
import com.cocauto.helper.ui.components.SettingDivider
import com.cocauto.helper.ui.components.SettingGroupLabel
import com.cocauto.helper.ui.components.SettingSwitchRow
import com.cocauto.helper.ui.components.SingleChoiceChipRow
import com.cocauto.helper.ui.components.StatusPill
import com.cocauto.helper.ui.theme.ClashElixir
import com.cocauto.helper.ui.theme.ClashEmerald
import com.cocauto.helper.ui.theme.ClashGold
import com.cocauto.helper.ui.theme.ClashSky
import com.cocauto.helper.ui.theme.TextSecondary
import java.text.NumberFormat
import java.util.Locale

private enum class QuestListFilter(val label: String) {
    AUTO_ONLY("Tự cày"),
    ALL("Tất cả"),
    HOME("Làng Chính"),
    BUILDER("Thợ xây"),
    SEASON("Thử thách Mùa"),
    MANUAL("Thủ công"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuestsTab(
    config: BotConfig,
    runtime: BotRuntimeSnapshot,
    onUpdateConfig: ((BotConfig) -> BotConfig) -> Unit,
    onStartQuestHunterMode: () -> Unit,
    onScanGemQuestsNow: () -> Unit,
    onPinQuest: (String) -> Unit,
    onMoveQuestUp: (String) -> Unit,
    onMoveQuestDown: (String) -> Unit,
    onResetQuestOrder: () -> Unit,
    onToggleQuestEnabled: (String) -> Unit,
    onClearQuestCooldown: (String) -> Unit,
    onClearDetectedQuests: () -> Unit,
) {
    val quest = config.questGem
    val nowMs = System.currentTimeMillis()
    val rankedQuests = GemQuestPlanner.rankQuests(
        quests = runtime.detectedQuests,
        config = quest,
        cooldownUntilMs = runtime.questCooldownUntilMs,
        nowMs = nowMs,
    )
    val activeTarget = runtime.activeQuestTarget ?: GemQuestPlanner.pickActiveTarget(
        quests = rankedQuests,
        config = quest,
        cooldownUntilMs = runtime.questCooldownUntilMs,
        nowMs = nowMs,
    )
    val isRunningQuestMode = (runtime.status == BotRunStatus.RUNNING || runtime.status == BotRunStatus.WAITING_GAME) &&
        config.runMode == BotRunMode.QUEST_HUNTER

    var selectedFilter by rememberSaveable { mutableStateOf(QuestListFilter.AUTO_ONLY) }

    val actionableQueue = rankedQuests.filter { !it.claimableNow && GemQuestPlanner.isQuestEnabledForAuto(it, quest) }
    val actionableCount = rankedQuests.count { it.isAutoActionable }
    val totalGemsAvailable = rankedQuests.sumOf { it.gemReward }

    val filteredQuests = when (selectedFilter) {
        QuestListFilter.AUTO_ONLY -> rankedQuests.filter { it.isAutoActionable || it.claimableNow }
        QuestListFilter.ALL -> rankedQuests
        QuestListFilter.HOME -> rankedQuests.filter { it.source == GemQuestSource.HOME_ACHIEVEMENT }
        QuestListFilter.BUILDER -> rankedQuests.filter { it.source == GemQuestSource.BUILDER_ACHIEVEMENT }
        QuestListFilter.SEASON -> rankedQuests.filter { it.source == GemQuestSource.SEASON_CHALLENGE }
        QuestListFilter.MANUAL -> rankedQuests.filter { !it.isAutoActionable && !it.claimableNow }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. HERO CONTROL CARD — "Cắm Auto Hoàn thành từng mục 1"
        SectionCard(
            title = "Auto Cày Nhiệm vụ từng mục 1",
            subtitle = "Khóa mục #1 → tự cày theo đúng chiến thuật → bấm Nhận Gem → chuyển mục #2",
            icon = Icons.Default.Diamond,
            accentColor = if (isRunningQuestMode) ClashEmerald else ClashGold,
            badgeText = when {
                isRunningQuestMode -> "ĐANG CÀY"
                actionableCount > 0 -> "$actionableCount mục tự cày"
                else -> "Sẵn sàng"
            },
            badgeColor = if (isRunningQuestMode) ClashEmerald else ClashGold,
        ) {
            // Active #1 Target Live Focus Card
            if (activeTarget != null) {
                val baseProg = runtime.activeQuestBaselineProgress[activeTarget.id] ?: activeTarget.currentProgress
                val sessionGain = (activeTarget.currentProgress - baseProg).coerceAtLeast(0L)
                val recheckCap = quest.recheckEveryActions.coerceIn(1, 10)

                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF0E2618)),
                    border = BorderStroke(1.2.dp, ClashEmerald.copy(alpha = 0.60f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Mục tiêu #1: ${activeTarget.title}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = ClashEmerald,
                                modifier = Modifier.weight(1f),
                            )
                            if (activeTarget.gemReward > 0) {
                                StatusPill(text = "+${activeTarget.gemReward} Gem", color = ClashGold)
                            }
                        }
                        if (activeTarget.description.isNotBlank()) {
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = activeTarget.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFCDE9D6),
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            StatusPill(text = activeTarget.actionType.label, color = ClashSky)
                            StatusPill(
                                text = "${formatGrouped(activeTarget.currentProgress)} / ${formatGrouped(activeTarget.targetProgress)} (${activeTarget.progressPercent}%)",
                                color = ClashEmerald,
                            )
                            if (sessionGain > 0L) {
                                StatusPill(text = "+${formatGrouped(sessionGain)} phiên này", color = ClashGold)
                            }
                            if (quest.pinnedQuestId == activeTarget.id) {
                                StatusPill(text = "Đã ghim #1", color = ClashGold)
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Chiến thuật: ${activeTarget.actionType.strategyHint}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF9ED4B1),
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { (activeTarget.progressPercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                            color = ClashEmerald,
                            trackColor = Color(0xFF1D3B28),
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Còn thiếu: ${formatGrouped(activeTarget.remaining)} • Quét tiến độ sau ${runtime.questActionsSinceLastCheck}/$recheckCap lượt",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            // Session Completed Celebrations Banner
            if (runtime.completedQuestTitlesSession.isNotEmpty()) {
                Card(
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF231D0B)),
                    border = BorderStroke(1.dp, ClashGold.copy(alpha = 0.50f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = ClashGold,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Đã xong phiên này (${runtime.completedQuestTitlesSession.size}): ${runtime.completedQuestTitlesSession.take(3).joinToString(" • ")}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = ClashGold,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            // Primary 1-tap Start Quest Hunter Mode button
            Button(
                onClick = onStartQuestHunterMode,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isRunningQuestMode) ClashGold else ClashEmerald,
                    contentColor = Color(0xFF071A0A),
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Icon(
                    imageVector = if (isRunningQuestMode) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = null,
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isRunningQuestMode) {
                        "Đang cày từng mục 1 • Tạm dừng"
                    } else {
                        "Cắm Auto Cày từng mục 1"
                    },
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Scan All Achievements + Clear buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onScanGemQuestsNow,
                    enabled = !runtime.questScanInProgress,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, ClashSky.copy(alpha = 0.65f)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    if (runtime.questScanInProgress) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = ClashSky,
                        )
                    } else {
                        Icon(Icons.Default.Radar, contentDescription = null, tint = ClashSky, modifier = Modifier.size(18.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (runtime.questScanInProgress) "Đang quét Thành tích..." else "Quét toàn bộ Thành tích",
                        color = ClashSky,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (rankedQuests.isNotEmpty()) {
                    OutlinedButton(
                        onClick = onClearDetectedQuests,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    ) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Xóa danh sách", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        // 2. SEQUENTIAL QUEUE CARD — Reorder, Pin, Toggle individual missions!
        SectionCard(
            title = "Hàng đợi Nhiệm vụ (${rankedQuests.size} mục)",
            subtitle = if (totalGemsAvailable > 0) {
                "Tổng thưởng còn lại: +${formatGrouped(totalGemsAvailable.toLong())} Gem • Ghim hoặc chỉnh thứ tự ▲/▼"
            } else {
                "Quét Hồ sơ (Làng Chính + Thợ xây) & Thử thách Mùa để lên danh sách tự cày"
            },
            icon = Icons.Default.PushPin,
            accentColor = ClashSky,
            badgeText = if (totalGemsAvailable > 0) "+$totalGemsAvailable Gem" else "0 mục",
            badgeColor = ClashGold,
        ) {
            if (rankedQuests.isEmpty()) {
                Card(
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF151C24)),
                    border = BorderStroke(1.dp, Color(0xFF283442)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Chưa có dữ liệu nhiệm vụ.\n1. Mở Clash of Clans (Làng Chính hoặc Hồ sơ → Thành tích)\n2. Bấm 'Quét toàn bộ Thành tích' để bot tự cuộn đọc toàn bộ Làng Chính, Căn cứ Thợ xây & Thử thách Mùa\n3. Chọn thứ tự mục muốn cày rồi bấm 'Cắm Auto Cày Nhiệm vụ từng mục 1'!",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        modifier = Modifier.padding(11.dp),
                    )
                }
            } else {
                // Filter Strip
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    QuestListFilter.entries.forEach { filter ->
                        val count = when (filter) {
                            QuestListFilter.AUTO_ONLY -> rankedQuests.count { it.isAutoActionable || it.claimableNow }
                            QuestListFilter.ALL -> rankedQuests.size
                            QuestListFilter.HOME -> rankedQuests.count { it.source == GemQuestSource.HOME_ACHIEVEMENT }
                            QuestListFilter.BUILDER -> rankedQuests.count { it.source == GemQuestSource.BUILDER_ACHIEVEMENT }
                            QuestListFilter.SEASON -> rankedQuests.count { it.source == GemQuestSource.SEASON_CHALLENGE }
                            QuestListFilter.MANUAL -> rankedQuests.count { !it.isAutoActionable && !it.claimableNow }
                        }
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { selectedFilter = filter },
                            label = { Text("${filter.label} ($count)") },
                            shape = RoundedCornerShape(10.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ClashSky.copy(alpha = 0.22f),
                                selectedLabelColor = ClashSky,
                            ),
                        )
                    }
                }

                if (quest.customQuestOrder.isNotEmpty() || quest.pinnedQuestId.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        OutlinedButton(
                            onClick = onResetQuestOrder,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Đặt lại thứ tự tự động", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                if (filteredQuests.isEmpty()) {
                    Text(
                        text = "Không có mục nào trong nhóm '${selectedFilter.label}'.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        filteredQuests.forEach { item ->
                            val queueIndex = actionableQueue.indexOfFirst { it.id == item.id }
                            val isCooling = GemQuestPlanner.isQuestOnCooldown(item.id, runtime.questCooldownUntilMs, nowMs)
                            val cooldownReason = runtime.questCooldownReasons[item.id].orEmpty()
                            val cooldownMinsLeft = if (isCooling) {
                                (((runtime.questCooldownUntilMs[item.id] ?: nowMs) - nowMs) / 60_000L).coerceAtLeast(1L)
                            } else {
                                0L
                            }
                            val baseProg = runtime.activeQuestBaselineProgress[item.id] ?: item.currentProgress
                            val sessionGain = (item.currentProgress - baseProg).coerceAtLeast(0L)

                            SequentialQuestItemCard(
                                item = item,
                                queueRank = if (queueIndex >= 0) queueIndex + 1 else null,
                                isTopTarget = item.id == activeTarget?.id,
                                isPinned = quest.pinnedQuestId == item.id && quest.pinnedQuestId.isNotBlank(),
                                isEnabledByUser = item.id !in quest.disabledQuestIds && item.actionType in quest.enabledActionTypes,
                                canMoveUp = queueIndex > 0,
                                canMoveDown = queueIndex in 0 until (actionableQueue.size - 1),
                                isCoolingDown = isCooling,
                                cooldownReason = cooldownReason,
                                cooldownMinsLeft = cooldownMinsLeft,
                                sessionGain = sessionGain,
                                onPin = { onPinQuest(item.id) },
                                onMoveUp = { onMoveQuestUp(item.id) },
                                onMoveDown = { onMoveQuestDown(item.id) },
                                onToggleEnabled = { onToggleQuestEnabled(item.id) },
                                onRetryNow = { onClearQuestCooldown(item.id) },
                            )
                        }
                    }
                }
            }
        }

        // 3. EXECUTION & STRATEGY SETTINGS (Collapsible)
        ExpandableSectionCard(
            title = "Cài đặt chiến thuật Cày từng mục 1",
            subtitle = "Chu kỳ kiểm tra tiến độ, bộ lọc mục tiêu DE/Vàng/Dầu & quyền dọn cây",
            icon = Icons.Default.Tune,
            accentColor = if (quest.enabled) ClashEmerald else TextSecondary,
            badgeText = if (quest.enabled) "Bật • ${quest.recheckEveryActions} lượt" else "Đang tắt",
            badgeColor = if (quest.enabled) ClashEmerald else TextSecondary,
            initiallyExpanded = false,
        ) {
            SettingSwitchRow(
                title = "Bật hệ thống Auto Nhiệm vụ nhận Gem",
                subtitle = "Chỉ thực hiện thao tác miễn phí — tuyệt đối không mua Vé Vàng hay tiêu Gem",
                checked = quest.enabled,
                onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(enabled = v)) } },
            )
            SettingDivider()
            SettingSwitchRow(
                title = "Khóa cày từng mục 1 (xong mục #1 mới sang #2)",
                subtitle = "Tự động bỏ qua tạm thời nếu mục #1 đang chờ cây mọc hoặc chờ Thợ xây",
                checked = quest.sequentialMode,
                onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(sequentialMode = v)) } },
            )

            SettingDivider()
            SettingGroupLabel("Thứ tự xếp tự động (khi chưa ghim/kéo thứ tự):")
            SingleChoiceChipRow(
                options = listOf(
                    QuestPriorityMode.CLOSEST_TO_COMPLETION to "Sắp xong nhất (%)",
                    QuestPriorityMode.HIGHEST_GEM_REWARD to "Nhiều Gem nhất",
                    QuestPriorityMode.FEWEST_REMAINING to "Ít lượt thiếu nhất",
                ),
                selected = quest.questPriorityMode,
                onSelect = { mode -> onUpdateConfig { it.copy(questGem = it.questGem.copy(questPriorityMode = mode)) } },
            )

            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IntNumberField(
                    label = "Quét tiến độ sau mỗi",
                    value = quest.recheckEveryActions,
                    min = 1,
                    max = 10,
                    suffix = "lượt",
                    onValueChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(recheckEveryActions = v)) } },
                    modifier = Modifier.weight(1f),
                )
                IntNumberField(
                    label = "Quét nền (chế độ Farm)",
                    value = quest.checkIntervalMinutes,
                    min = 2,
                    max = 120,
                    suffix = "phút",
                    onValueChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(checkIntervalMinutes = v)) } },
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LongNumberField(
                    label = "DE tối thiểu (Trộm cướp)",
                    value = quest.darkElixirQuestMinLoot,
                    onValueChange = { v ->
                        onUpdateConfig { it.copy(questGem = it.questGem.copy(darkElixirQuestMinLoot = v.coerceIn(100L, 15_000L))) }
                    },
                    modifier = Modifier.weight(1f),
                )
                LongNumberField(
                    label = "Vàng/Dầu (Cày kho)",
                    value = quest.goldElixirQuestMinLoot,
                    onValueChange = { v ->
                        onUpdateConfig { it.copy(questGem = it.questGem.copy(goldElixirQuestMinLoot = v.coerceIn(30_000L, 1_500_000L))) }
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            SettingDivider()
            SettingGroupLabel("Nhóm chiến thuật cho phép Bot tự cày:")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                GemQuestActionType.ALL_AUTO_ACTIONABLE.forEach { actionType ->
                    val selected = actionType in quest.enabledActionTypes
                    FilterChip(
                        selected = selected,
                        onClick = {
                            val next = if (selected) {
                                quest.enabledActionTypes - actionType
                            } else {
                                quest.enabledActionTypes + actionType
                            }
                            onUpdateConfig { it.copy(questGem = it.questGem.copy(enabledActionTypes = next)) }
                        },
                        label = { Text(actionType.label) },
                        shape = RoundedCornerShape(10.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ClashEmerald.copy(alpha = 0.22f),
                            selectedLabelColor = ClashEmerald,
                        ),
                    )
                }
            }

            SettingDivider()
            SettingSwitchRow(
                title = "Tự dọn cây / bụi / đá (Gọn gàng và Sạch sẽ)",
                subtitle = "Chỉ dọn chướng ngại vật thường — bảo vệ vật phẩm sự kiện & không tiêu Gem",
                checked = quest.autoClearObstacles,
                onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(autoClearObstacles = v)) } },
            )
            if (quest.autoClearObstacles) {
                Spacer(modifier = Modifier.height(6.dp))
                SettingSwitchRow(
                    title = "Dọn thêm cây/đá ở Căn cứ Thợ xây khi Làng Chính hết cây",
                    checked = quest.autoClearBuilderBaseObstacles,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(autoClearBuilderBaseObstacles = v)) } },
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LongNumberField(
                        label = "Giá dọn tối đa",
                        value = quest.maxObstacleClearCost,
                        onValueChange = { v ->
                            onUpdateConfig { it.copy(questGem = it.questGem.copy(maxObstacleClearCost = v.coerceIn(250L, 100_000L))) }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    IntNumberField(
                        label = "Cây / lượt",
                        value = quest.maxObstaclesPerCycle,
                        min = 1,
                        max = 5,
                        onValueChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(maxObstaclesPerCycle = v)) } },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            SettingDivider()
            SettingSwitchRow(
                title = "Tự chuyển Làng Chính ↔ Căn cứ Thợ xây cày Gem",
                checked = quest.autoSwitchVillageForQuests,
                onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(autoSwitchVillageForQuests = v)) } },
            )
            SettingDivider()
            SettingSwitchRow(
                title = "Quét & bấm Nhận thưởng Thành tích Làng Chính",
                checked = quest.autoClaimAchievements,
                onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(autoClaimAchievements = v)) } },
            )
            SettingDivider()
            SettingSwitchRow(
                title = "Quét thêm Thành tích Căn cứ Thợ xây",
                checked = quest.scanBuilderAchievements,
                onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(scanBuilderAchievements = v)) } },
            )
            SettingDivider()
            SettingSwitchRow(
                title = "Quét & nhận thưởng Thử thách Mùa (Miễn phí)",
                checked = quest.autoClaimSeasonRewards,
                onCheckedChange = { v ->
                    onUpdateConfig {
                        it.copy(questGem = it.questGem.copy(autoClaimSeasonRewards = v, scanSeasonChallengesTab = v))
                    }
                },
            )
            SettingDivider()
            SettingSwitchRow(
                title = "Đổi vật phẩm tràn kho sang Gem miễn phí",
                checked = quest.autoConvertFullRewardsToGems,
                onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(autoConvertFullRewardsToGems = v)) } },
            )
            SettingDivider()
            SettingSwitchRow(
                title = "Tự tìm & dọn Hộp Ngọc (+25 Gem)",
                checked = quest.autoClearGemBox,
                onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(autoClearGemBox = v)) } },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SequentialQuestItemCard(
    item: GemQuestItem,
    queueRank: Int?,
    isTopTarget: Boolean,
    isPinned: Boolean,
    isEnabledByUser: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    isCoolingDown: Boolean,
    cooldownReason: String,
    cooldownMinsLeft: Long,
    sessionGain: Long,
    onPin: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onToggleEnabled: () -> Unit,
    onRetryNow: () -> Unit,
) {
    val accent = when {
        item.claimableNow -> ClashEmerald
        isTopTarget -> ClashGold
        isCoolingDown -> ClashElixir
        item.isAutoActionable && isEnabledByUser -> ClashSky
        else -> TextSecondary
    }
    val containerColor = when {
        item.claimableNow -> Color(0xFF0E2918)
        isTopTarget -> Color(0xFF241E0E)
        isCoolingDown -> Color(0xFF1D1524)
        else -> Color(0xFF151C24)
    }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(if (isTopTarget || item.claimableNow) 1.3.dp else 1.dp, accent.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (queueRank != null) "#$queueRank • ${item.title}" else item.title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (isTopTarget) ClashGold else Color(0xFFEAF2FA),
                    )
                    if (item.description.isNotBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = item.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            maxLines = 2,
                        )
                    }
                }
                if (item.isAutoActionable && !item.claimableNow) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Switch(
                        checked = isEnabledByUser,
                        onCheckedChange = { onToggleEnabled() },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF061B0D),
                            checkedTrackColor = ClashEmerald,
                        ),
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (item.claimableNow) {
                    StatusPill(text = "Nhận thưởng ngay", color = ClashEmerald)
                } else if (isTopTarget) {
                    StatusPill(text = "Đang chạy #1", color = ClashGold)
                }
                if (isPinned) {
                    StatusPill(text = "Đã ghim", color = ClashGold)
                }
                if (item.gemReward > 0) {
                    StatusPill(text = "+${item.gemReward} Gem", color = ClashEmerald)
                }
                StatusPill(
                    text = item.actionType.label,
                    color = if (item.isAutoActionable) ClashSky else TextSecondary,
                )
                StatusPill(
                    text = when (item.source) {
                        GemQuestSource.HOME_ACHIEVEMENT -> "Làng Chính"
                        GemQuestSource.BUILDER_ACHIEVEMENT -> "Thợ xây"
                        GemQuestSource.SEASON_CHALLENGE -> "Mùa giải"
                    },
                    color = TextSecondary,
                )
                StatusPill(
                    text = "${formatGrouped(item.currentProgress)}/${formatGrouped(item.targetProgress)} (${item.progressPercent}%)",
                    color = accent,
                )
                if (sessionGain > 0L) {
                    StatusPill(text = "+${formatGrouped(sessionGain)}", color = ClashEmerald)
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { (item.progressPercent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = accent,
                trackColor = Color(0xFF232E3B),
            )

            // Cooldown status callout with instant retry button
            AnimatedVisibility(visible = isCoolingDown) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = null,
                        tint = ClashElixir,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "${cooldownReason.ifBlank { "Tạm chờ" }} (~${cooldownMinsLeft}p)",
                        style = MaterialTheme.typography.labelSmall,
                        color = ClashElixir,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = onRetryNow,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("Thử lại", style = MaterialTheme.typography.labelSmall, color = ClashSky)
                    }
                }
            }

            // Per-item Pin & Sequential Queue Reorder Row (for enabled auto-actionable items)
            if (item.isAutoActionable && !item.claimableNow && isEnabledByUser) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedButton(
                        onClick = onPin,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, if (isPinned) ClashGold else ClashSky.copy(alpha = 0.5f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Default.PushPin,
                            contentDescription = null,
                            tint = if (isPinned) ClashGold else ClashSky,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = if (isPinned) "Bỏ ghim #1" else "Chạy mục này trước",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isPinned) ClashGold else ClashSky,
                        )
                    }
                    IconButton(
                        onClick = onMoveUp,
                        enabled = canMoveUp,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ArrowUpward,
                            contentDescription = "Đưa lên trước",
                            tint = if (canMoveUp) ClashSky else TextSecondary.copy(alpha = 0.35f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = onMoveDown,
                        enabled = canMoveDown,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ArrowDownward,
                            contentDescription = "Đưa xuống sau",
                            tint = if (canMoveDown) ClashSky else TextSecondary.copy(alpha = 0.35f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun formatGrouped(value: Long): String {
    return NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN")).format(value)
}
