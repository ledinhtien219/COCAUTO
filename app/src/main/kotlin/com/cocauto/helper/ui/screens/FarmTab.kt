package com.cocauto.helper.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Diamond
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.HomeRepairService
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.MilitaryTech
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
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
import com.cocauto.helper.model.BotRuntimeSnapshot
import com.cocauto.helper.model.DeployEdge
import com.cocauto.helper.model.DeployStrategyType
import com.cocauto.helper.model.FullStorageAction
import com.cocauto.helper.model.FullStorageCondition
import com.cocauto.helper.model.GemQuestActionType
import com.cocauto.helper.model.GemQuestItem
import com.cocauto.helper.model.LootMatchMode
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FarmTab(
    config: BotConfig,
    runtime: BotRuntimeSnapshot,
    onUpdateConfig: ((BotConfig) -> BotConfig) -> Unit,
    onScanGemQuestsNow: () -> Unit,
    onToggleQuestEnabled: (String) -> Unit,
    onClearDetectedQuests: () -> Unit,
) {
    val home = config.homeFarm
    val quest = config.questGem
    val bb = config.builderBase
    val safety = config.safety
    var showAdvancedDeploy by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. PRIMARY FARM CARD — Ultra clean & scannable!
        SectionCard(
            title = "Farm Nhà Chính",
            subtitle = "Clash Anytime • Đánh xong tự Về làng chạy lệnh tiếp theo",
            icon = Icons.Default.Bolt,
            accentColor = if (home.attackWhenArmyReady) ClashEmerald else ClashGold,
            badgeText = if (home.attackWhenArmyReady) "CHIẾN NGAY" else "LỌC NHÀ",
            badgeColor = if (home.attackWhenArmyReady) ClashEmerald else ClashGold,
        ) {
            SettingSwitchRow(
                title = "Đủ quân là chiến ngay",
                subtitle = "Bỏ qua mọi bộ lọc Vàng/Dầu — hễ đủ quân là đánh ngay nhà đầu tiên",
                checked = home.attackWhenArmyReady,
                onCheckedChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(attackWhenArmyReady = v)) } },
            )

            if (home.attackWhenArmyReady) {
                Spacer(modifier = Modifier.height(6.dp))
                Card(
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF0E2616)),
                    border = BorderStroke(1.dp, ClashEmerald.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "✓ Đang chạy nhanh: Có quân trên thanh thả lính là đánh luôn, không cần chờ đủ điều kiện.",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = ClashEmerald,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            SettingDivider()
            SettingSwitchRow(
                title = "Tự động tìm nhà & đánh",
                checked = home.autoAttack,
                onCheckedChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(autoAttack = v)) } },
            )
            SettingDivider()
            SettingSwitchRow(
                title = "Thu hoạch mỏ tài nguyên",
                subtitle = "Tự quét & chạm bong bóng Vàng / Dầu / DE",
                checked = home.autoCollectResources,
                onCheckedChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(autoCollectResources = v)) } },
            )
            SettingDivider()
            SettingSwitchRow(
                title = "Thu hoạch Xe cướp (Loot Cart)",
                checked = home.collectLootCart,
                onCheckedChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(collectLootCart = v)) } },
            )

            // Detailed loot filter ONLY shown when user disables Fast Attack mode
            AnimatedVisibility(visible = !home.attackWhenArmyReady) {
                Column {
                    SettingDivider()
                    SettingGroupLabel("Cài nhanh ngưỡng lọc theo cấp TH:")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AssistChip(
                            onClick = {
                                onUpdateConfig {
                                    it.copy(
                                        homeFarm = it.homeFarm.copy(
                                            lootMatchMode = LootMatchMode.COMBINED_SUM,
                                            minCombinedGoldElixir = 40_000L,
                                            minGold = 20_000L,
                                            minElixir = 20_000L,
                                            minDarkElixir = 0L,
                                        ),
                                    )
                                }
                            },
                            label = { Text("TH 3–6 (40K)") },
                        )
                        AssistChip(
                            onClick = {
                                onUpdateConfig {
                                    it.copy(
                                        homeFarm = it.homeFarm.copy(
                                            lootMatchMode = LootMatchMode.COMBINED_SUM,
                                            minCombinedGoldElixir = 250_000L,
                                            minGold = 120_000L,
                                            minElixir = 120_000L,
                                            minDarkElixir = 500L,
                                        ),
                                    )
                                }
                            },
                            label = { Text("TH 7–9 (250K)") },
                        )
                        AssistChip(
                            onClick = {
                                onUpdateConfig {
                                    it.copy(
                                        homeFarm = it.homeFarm.copy(
                                            lootMatchMode = LootMatchMode.COMBINED_SUM,
                                            minCombinedGoldElixir = 600_000L,
                                            minGold = 300_000L,
                                            minElixir = 300_000L,
                                            minDarkElixir = 2_500L,
                                        ),
                                    )
                                }
                            },
                            label = { Text("TH 10–12 (600K)") },
                        )
                        AssistChip(
                            onClick = {
                                onUpdateConfig {
                                    it.copy(
                                        homeFarm = it.homeFarm.copy(
                                            lootMatchMode = LootMatchMode.COMBINED_SUM,
                                            minCombinedGoldElixir = 900_000L,
                                            minGold = 450_000L,
                                            minElixir = 450_000L,
                                            minDarkElixir = 4_500L,
                                        ),
                                    )
                                }
                            },
                            label = { Text("TH 13+ (900K)") },
                        )
                    }

                    SettingGroupLabel("Điều kiện lọc:")
                    SingleChoiceChipRow(
                        options = listOf(
                            LootMatchMode.COMBINED_SUM to "Tổng Vàng + Dầu",
                            LootMatchMode.ALL_MATCH to "Đạt tất cả",
                            LootMatchMode.ANY_MATCH to "Đạt 1 trong 3",
                        ),
                        selected = home.lootMatchMode,
                        onSelect = { m -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(lootMatchMode = m)) } },
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    if (home.lootMatchMode == LootMatchMode.COMBINED_SUM) {
                        LongNumberField(
                            label = "Tổng Vàng + Dầu tối thiểu",
                            value = home.minCombinedGoldElixir,
                            onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(minCombinedGoldElixir = v)) } },
                        )
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            LongNumberField(
                                label = "Vàng tối thiểu",
                                value = home.minGold,
                                onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(minGold = v)) } },
                                modifier = Modifier.weight(1f),
                            )
                            LongNumberField(
                                label = "Dầu tối thiểu",
                                value = home.minElixir,
                                onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(minElixir = v)) } },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LongNumberField(
                            label = "Dầu Đen (0 = bỏ)",
                            value = home.minDarkElixir,
                            onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(minDarkElixir = v)) } },
                            modifier = Modifier.weight(1f),
                        )
                        IntNumberField(
                            label = "Số Next tối đa",
                            value = home.maxNextCount,
                            min = 1,
                            max = 200,
                            onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(maxNextCount = v)) } },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    SettingSwitchRow(
                        title = "Đánh luôn nếu chạm giới hạn Next",
                        checked = home.attackWhenMaxNextReached,
                        onCheckedChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(attackWhenMaxNextReached = v)) } },
                    )
                }
            }
        }

        // 1.5. SMART GEM QUEST RADAR & AUTO-HUNTER
        val rankedQuests = GemQuestPlanner.rankQuests(runtime.detectedQuests, quest)
        val activeTargetId = runtime.activeQuestTarget?.id
        var showAllDetectedQuests by rememberSaveable { mutableStateOf(false) }

        ExpandableSectionCard(
            title = "Nhận diện & Cày Nhiệm vụ nhận Gem",
            subtitle = "Quét tiến độ Thành tích (2 làng) + Thử thách Mùa, dọn cây & ưu tiên mốc sắp xong",
            icon = Icons.Default.Diamond,
            accentColor = if (quest.enabled) ClashEmerald else TextSecondary,
            badgeText = when {
                !quest.enabled -> "Đang tắt"
                rankedQuests.isNotEmpty() -> "${rankedQuests.size} NV • ${quest.checkIntervalMinutes}p"
                else -> "Bật • ${quest.checkIntervalMinutes}p"
            },
            badgeColor = if (quest.enabled) ClashEmerald else TextSecondary,
            initiallyExpanded = true,
        ) {
            SettingSwitchRow(
                title = "Bật Auto nhận diện & cày Nhiệm vụ Gem",
                subtitle = "Chỉ làm hành động miễn phí — tuyệt đối không mua Vé Vàng hay tiêu Gem",
                checked = quest.enabled,
                onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(enabled = v)) } },
            )

            AnimatedVisibility(visible = quest.enabled) {
                Column {
                    SettingDivider()

                    // On-demand Quest Radar Scan + Clear controls
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = onScanGemQuestsNow,
                            enabled = !runtime.questScanInProgress,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ClashEmerald,
                                contentColor = Color(0xFF071A0A),
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            if (runtime.questScanInProgress) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = Color(0xFF071A0A),
                                )
                            } else {
                                Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (runtime.questScanInProgress) "Đang quét nhiệm vụ..." else "Quét nhiệm vụ ngay",
                                fontWeight = FontWeight.Bold,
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

                    // Live Detected Quest List (with per-quest Enable/Disable toggle!)
                    Spacer(modifier = Modifier.height(10.dp))
                    if (rankedQuests.isEmpty()) {
                        Card(
                            shape = RoundedCornerShape(10.dp),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF151C24)),
                            border = BorderStroke(1.dp, Color(0xFF283442)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Chưa có dữ liệu nhiệm vụ. Bấm 'Quét nhiệm vụ ngay' (hoặc chạy Auto) để đọc tiến độ Thành tích Làng Chính, Căn cứ Thợ xây & Thử thách Mùa.",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    } else {
                        val totalGemsAvailable = rankedQuests.sumOf { it.gemReward }
                        val actionableCount = rankedQuests.count { it.isAutoActionable }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Danh sách đã nhận diện (${rankedQuests.size} mục • $actionableCount tự cày)",
                                style = MaterialTheme.typography.labelLarge,
                                color = ClashSky,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            if (totalGemsAvailable > 0) {
                                StatusPill(text = "+$totalGemsAvailable Gem", color = ClashGold)
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))

                        val visibleQuests = if (showAllDetectedQuests) rankedQuests else rankedQuests.take(5)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            visibleQuests.forEach { item ->
                                DetectedGemQuestCard(
                                    item = item,
                                    isTopTarget = item.id == activeTargetId,
                                    isEnabledByUser = item.id !in quest.disabledQuestIds && item.actionType in quest.enabledActionTypes,
                                    onToggle = { onToggleQuestEnabled(item.id) },
                                )
                            }
                        }

                        if (rankedQuests.size > 5) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { showAllDetectedQuests = !showAllDetectedQuests }
                                    .padding(top = 6.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (showAllDetectedQuests) "Thu gọn danh sách" else "Xem thêm ${rankedQuests.size - 5} nhiệm vụ khác",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ClashSky,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Icon(
                                    imageVector = if (showAllDetectedQuests) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    tint = ClashSky,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    // Priority Ordering Selector
                    SettingDivider()
                    SettingGroupLabel("Thứ tự ưu tiên cày nhiệm vụ nhận Gem:")
                    SingleChoiceChipRow(
                        options = listOf(
                            QuestPriorityMode.CLOSEST_TO_COMPLETION to "Sắp xong nhất (%)",
                            QuestPriorityMode.HIGHEST_GEM_REWARD to "Nhiều Gem nhất",
                            QuestPriorityMode.FEWEST_REMAINING to "Ít lượt thiếu nhất",
                        ),
                        selected = quest.questPriorityMode,
                        onSelect = { mode -> onUpdateConfig { it.copy(questGem = it.questGem.copy(questPriorityMode = mode)) } },
                    )

                    // Action Category Customization Chips
                    SettingGroupLabel("Nhóm nhiệm vụ cho phép Bot tự cày:")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf(
                            GemQuestActionType.HOME_BATTLE to "Đánh Làng Chính",
                            GemQuestActionType.BUILDER_BATTLE to "Đánh Thợ xây",
                            GemQuestActionType.CLEAR_OBSTACLES to "Dọn cây / đá",
                            GemQuestActionType.COLLECT_RESOURCES to "Thu tài nguyên",
                        ).forEach { (actionType, label) ->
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
                                label = { Text(label) },
                                shape = RoundedCornerShape(10.dp),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = ClashEmerald.copy(alpha = 0.22f),
                                    selectedLabelColor = ClashEmerald,
                                ),
                            )
                        }
                    }

                    // Cross-Village Hunting & Near-Complete Boost
                    SettingDivider()
                    SettingSwitchRow(
                        title = "Tự chuyển Nhà Chính ↔ Nhà Thợ xây cày Gem",
                        subtitle = "Khi nhiệm vụ ưu tiên #1 ở Nhà Thợ xây, tự đi thuyền sang đánh xong rồi quay lại",
                        checked = quest.autoSwitchVillageForQuests,
                        onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(autoSwitchVillageForQuests = v)) } },
                    )
                    SettingDivider()
                    SettingSwitchRow(
                        title = "Tăng tốc đánh khi nhiệm vụ sắp cán mốc (≥ ${quest.nearCompleteThresholdPercent}%)",
                        subtitle = "Tạm nới nhẹ điều kiện lọc nhà (tối đa 8 Next) để đánh nốt vài trận lấy Gem ngay",
                        checked = quest.boostNearCompleteHomeQuests,
                        onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(boostNearCompleteHomeQuests = v)) } },
                    )

                    // Obstacle Clearing Customization (Trees/Bushes/Rocks -> Nice and Tidy + 0..6 Gems!)
                    SettingDivider()
                    SettingSwitchRow(
                        title = "Tự dọn cây / bụi / đá kiếm Gem (Người dọn vườn)",
                        subtitle = "Chỉ dọn cây thường khi có Thợ rảnh — bảo vệ vật phẩm sự kiện & không tiêu Gem",
                        checked = quest.autoClearObstacles,
                        onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(autoClearObstacles = v)) } },
                    )
                    if (quest.autoClearObstacles) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            LongNumberField(
                                label = "Giá dọn tối đa",
                                value = quest.maxObstacleClearCost,
                                onValueChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(maxObstacleClearCost = v.coerceIn(250L, 100_000L))) } },
                                modifier = Modifier.weight(1f),
                            )
                            IntNumberField(
                                label = "Cây / chu kỳ",
                                value = quest.maxObstaclesPerCycle,
                                min = 1,
                                max = 5,
                                onValueChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(maxObstaclesPerCycle = v)) } },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    // Scanning & Claiming Controls
                    SettingDivider()
                    SettingSwitchRow(
                        title = "Quét & nhận Thành tích Làng Chính (+5 → +2.000 Gem)",
                        checked = quest.autoClaimAchievements,
                        onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(autoClaimAchievements = v)) } },
                    )
                    SettingDivider()
                    SettingSwitchRow(
                        title = "Quét thêm Thành tích Căn cứ Thợ xây",
                        subtitle = "Tự chuyển sang tab Căn cứ Thợ xây trong Hồ sơ để đọc & nhận Gem",
                        checked = quest.scanBuilderAchievements,
                        onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(scanBuilderAchievements = v)) } },
                    )
                    SettingDivider()
                    SettingSwitchRow(
                        title = "Quét & nhận thưởng Thử thách Mùa (Miễn phí)",
                        subtitle = "Đọc nhiệm vụ đang mở trên tab Thử thách và nhận quà miễn phí ở Phần thưởng",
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
                        subtitle = "Nếu thuốc phép đầy kho khi nhận thưởng, tự xác nhận đổi ra +10~50 Gem",
                        checked = quest.autoConvertFullRewardsToGems,
                        onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(autoConvertFullRewardsToGems = v)) } },
                    )
                    SettingDivider()
                    SettingSwitchRow(
                        title = "Tự tìm & dọn Hộp Ngọc (+25 Gem)",
                        subtitle = "Khi có Thợ rảnh, xác nhận đúng OCR 'Hộp Ngọc' rồi mới cho dọn",
                        checked = quest.autoClearGemBox,
                        onCheckedChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(autoClearGemBox = v)) } },
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    IntNumberField(
                        label = "Chu kỳ quét lại nhiệm vụ & dọn cây",
                        value = quest.checkIntervalMinutes,
                        min = 2,
                        max = 120,
                        suffix = "phút",
                        onValueChange = { v -> onUpdateConfig { it.copy(questGem = it.questGem.copy(checkIntervalMinutes = v)) } },
                    )
                }
            }
        }

        // 2. TROOP DEPLOYMENT STRATEGY (Essential choices upfront, rare slot overrides tucked cleanly!)
        val strategyLabel = when (home.deployStrategy) {
            DeployStrategyType.FOUR_SIDES_SURROUND -> "Rải 4 cạnh"
            DeployStrategyType.FOCUSED_DIRECTION -> "Dồn hướng"
            DeployStrategyType.PACED_WAVES -> "Theo nhịp"
        }
        ExpandableSectionCard(
            title = "Chiến thuật thả quân",
            subtitle = "Tự nhận diện thanh lính • Giữ nhả quân siêu nhanh",
            icon = Icons.Default.MilitaryTech,
            accentColor = ClashGold,
            badgeText = "$strategyLabel • ${home.maxBattleDurationSec}s",
            badgeColor = ClashGold,
            initiallyExpanded = true,
        ) {
            SingleChoiceChipRow(
                options = listOf(
                    DeployStrategyType.FOUR_SIDES_SURROUND to "Rải 4 cạnh",
                    DeployStrategyType.FOCUSED_DIRECTION to "Dồn 1–2 hướng",
                    DeployStrategyType.PACED_WAVES to "Thả theo nhịp",
                ),
                selected = home.deployStrategy,
                onSelect = { s -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(deployStrategy = s)) } },
            )

            if (home.deployStrategy != DeployStrategyType.FOUR_SIDES_SURROUND) {
                SettingGroupLabel("Hướng thả quân:")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        DeployEdge.NW to "Tây-Bắc (NW)",
                        DeployEdge.NE to "Đông-Bắc (NE)",
                        DeployEdge.SW to "Tây-Nam (SW)",
                        DeployEdge.SE to "Đông-Nam (SE)",
                    ).forEach { (edge, label) ->
                        val selected = edge in home.focusedEdges
                        FilterChip(
                            selected = selected,
                            onClick = {
                                val next = if (selected && home.focusedEdges.size > 1) {
                                    home.focusedEdges - edge
                                } else {
                                    home.focusedEdges + edge
                                }
                                onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(focusedEdges = next)) }
                            },
                            label = { Text(label) },
                            shape = RoundedCornerShape(10.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ClashGold.copy(alpha = 0.22f),
                                selectedLabelColor = ClashGold,
                            ),
                        )
                    }
                }
            }

            if (home.deployStrategy == DeployStrategyType.PACED_WAVES) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IntNumberField(
                        label = "Số đợt sóng",
                        value = home.deployWaveCount,
                        min = 1,
                        max = 6,
                        onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(deployWaveCount = v)) } },
                        modifier = Modifier.weight(1f),
                    )
                    LongNumberField(
                        label = "Trễ mỗi đợt",
                        value = home.waveDelayMs,
                        suffix = "ms",
                        onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(waveDelayMs = v)) } },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            SettingDivider()
            SettingSwitchRow(
                title = "Đầu hàng sớm khi thả hết quân",
                subtitle = "Quay về làng sớm thay vì đợi lính dọn hết bản đồ",
                checked = home.earlySurrenderWhenTroopsEmpty,
                onCheckedChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(earlySurrenderWhenTroopsEmpty = v)) } },
            )
            if (home.earlySurrenderWhenTroopsEmpty) {
                Spacer(modifier = Modifier.height(4.dp))
                IntNumberField(
                    label = "Đợi thêm sau khi hết quân",
                    value = home.earlySurrenderWaitSec,
                    min = 5,
                    max = 90,
                    suffix = "giây",
                    onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(earlySurrenderWaitSec = v)) } },
                )
            }

            SettingDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showAdvancedDeploy = !showAdvancedDeploy }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (showAdvancedDeploy) "Ẩn tùy chỉnh ô lính & thời gian" else "Tùy chỉnh nâng cao (ô lính, tướng, phép, thời gian)",
                    style = MaterialTheme.typography.labelLarge,
                    color = ClashSky,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (showAdvancedDeploy) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = ClashSky,
                )
            }

            AnimatedVisibility(visible = showAdvancedDeploy) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IntNumberField(
                            label = "Bật skill Tướng sau",
                            value = home.triggerHeroAbilityAfterSec,
                            min = 0,
                            max = 45,
                            suffix = "s",
                            onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(triggerHeroAbilityAfterSec = v)) } },
                            modifier = Modifier.weight(1f),
                        )
                        IntNumberField(
                            label = "Tối đa 1 trận",
                            value = home.maxBattleDurationSec,
                            min = 25,
                            max = 210,
                            suffix = "s",
                            onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(maxBattleDurationSec = v)) } },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IntNumberField(
                            label = "Số ô lính dự phòng",
                            value = home.troopSlotCount,
                            min = 1,
                            max = 8,
                            onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(troopSlotCount = v)) } },
                            modifier = Modifier.weight(1f),
                        )
                        IntNumberField(
                            label = "Chạm / điểm",
                            value = home.tapsPerPoint,
                            min = 1,
                            max = 8,
                            onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(tapsPerPoint = v)) } },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    SettingSwitchRow(
                        title = "Bỏ qua ô lính hết (màu xám)",
                        checked = home.skipEmptySlots,
                        onCheckedChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(skipEmptySlots = v)) } },
                    )
                    SettingGroupLabel("Vị trí ô Tướng dự phòng:")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (4..10).forEach { slot ->
                            val chosen = slot in home.heroSlotIndices
                            FilterChip(
                                selected = chosen,
                                onClick = {
                                    val next = if (chosen) home.heroSlotIndices - slot else home.heroSlotIndices + slot
                                    onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(heroSlotIndices = next)) }
                                },
                                label = { Text("Ô $slot") },
                            )
                        }
                    }
                    SettingGroupLabel("Vị trí ô Phép dự phòng:")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (7..12).forEach { slot ->
                            val chosen = slot in home.spellSlotIndices
                            FilterChip(
                                selected = chosen,
                                onClick = {
                                    val next = if (chosen) home.spellSlotIndices - slot else home.spellSlotIndices + slot
                                    onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(spellSlotIndices = next)) }
                                },
                                label = { Text("Ô $slot") },
                            )
                        }
                    }
                }
            }
        }

        // 3. AUTO STOP WHEN STORAGE FULL (Collapsible — collapsed by default when OFF!)
        ExpandableSectionCard(
            title = "Tự dừng khi kho đầy",
            subtitle = "Tự đo % đầy thanh Vàng/Dầu và dừng hoặc tạm nghỉ chờ Thợ rảnh",
            icon = Icons.Default.Inventory2,
            accentColor = if (home.stopWhenStorageFull) ClashGold else TextSecondary,
            badgeText = if (home.stopWhenStorageFull) "Bật • ${home.fullStorageFillPercent}%" else "Đang tắt",
            badgeColor = if (home.stopWhenStorageFull) ClashGold else TextSecondary,
            initiallyExpanded = home.stopWhenStorageFull,
        ) {
            SettingSwitchRow(
                title = "Bật tự dừng / tạm nghỉ khi kho đầy",
                checked = home.stopWhenStorageFull,
                onCheckedChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(stopWhenStorageFull = v)) } },
            )

            AnimatedVisibility(visible = home.stopWhenStorageFull) {
                Column {
                    SettingGroupLabel("Hành động khi kho đầy:")
                    SingleChoiceChipRow(
                        options = listOf(
                            FullStorageAction.PAUSE_WAIT_BUILDER to "Nghỉ chờ Thợ",
                            FullStorageAction.STOP_BOT to "Dừng hẳn Auto",
                        ),
                        selected = home.fullStorageAction,
                        onSelect = { a -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(fullStorageAction = a)) } },
                    )

                    SettingGroupLabel("Điều kiện đầy:")
                    SingleChoiceChipRow(
                        options = listOf(
                            FullStorageCondition.GOLD_AND_ELIXIR to "Cả Vàng & Dầu",
                            FullStorageCondition.GOLD_OR_ELIXIR to "Vàng hoặc Dầu",
                            FullStorageCondition.ALL_INCLUDING_DE to "Vàng + Dầu + DE",
                        ),
                        selected = home.fullStorageCondition,
                        onSelect = { c -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(fullStorageCondition = c)) } },
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IntNumberField(
                            label = "Mức thanh màu",
                            value = home.fullStorageFillPercent,
                            min = 50,
                            max = 100,
                            suffix = "%",
                            onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(fullStorageFillPercent = v)) } },
                            modifier = Modifier.weight(1f),
                        )
                        if (home.fullStorageAction == FullStorageAction.PAUSE_WAIT_BUILDER) {
                            IntNumberField(
                                label = "Kiểm tra lại",
                                value = home.fullStorageRecheckMinutes,
                                min = 1,
                                max = 60,
                                suffix = "phút",
                                onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(fullStorageRecheckMinutes = v)) } },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LongNumberField(
                            label = "Mốc Vàng (0 = tự đo)",
                            value = home.fullStorageGoldCap,
                            onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(fullStorageGoldCap = v)) } },
                            modifier = Modifier.weight(1f),
                        )
                        LongNumberField(
                            label = "Mốc Dầu (0 = tự đo)",
                            value = home.fullStorageElixirCap,
                            onValueChange = { v -> onUpdateConfig { it.copy(homeFarm = it.homeFarm.copy(fullStorageElixirCap = v)) } },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // 4. BUILDER BASE AUTO FARM (Collapsible — tucked neatly when disabled!)
        ExpandableSectionCard(
            title = "Farm Nhà Thợ Xây (Builder Base)",
            subtitle = "Chuyển thuyền, kích Tháp Đồng Hồ và farm luân phiên",
            icon = Icons.Default.HomeRepairService,
            accentColor = if (bb.enabled) ClashElixir else TextSecondary,
            badgeText = if (bb.enabled) "Bật • ${bb.attacksPerCycle} trận" else "Đang tắt",
            badgeColor = if (bb.enabled) ClashElixir else TextSecondary,
            initiallyExpanded = bb.enabled,
        ) {
            SettingSwitchRow(
                title = "Bật Auto Nhà Thợ Xây (chế độ Cả 2 làng)",
                checked = bb.enabled,
                onCheckedChange = { v -> onUpdateConfig { it.copy(builderBase = it.builderBase.copy(enabled = v)) } },
            )
            SettingDivider()
            SettingSwitchRow(
                title = "Thu hoạch mỏ Vàng / Dầu Nhà Thợ Xây",
                checked = bb.collectResources,
                onCheckedChange = { v -> onUpdateConfig { it.copy(builderBase = it.builderBase.copy(collectResources = v)) } },
            )
            SettingDivider()
            SettingSwitchRow(
                title = "Kích hoạt Tháp Đồng Hồ (Clock Tower)",
                checked = bb.activateClockTower,
                onCheckedChange = { v -> onUpdateConfig { it.copy(builderBase = it.builderBase.copy(activateClockTower = v)) } },
            )
            SettingDivider()
            SettingSwitchRow(
                title = "Farm nhanh (thả hết rồi đầu hàng sớm)",
                checked = bb.fastSurrenderMode,
                onCheckedChange = { v -> onUpdateConfig { it.copy(builderBase = it.builderBase.copy(fastSurrenderMode = v)) } },
            )

            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IntNumberField(
                    label = "Số trận / vòng",
                    value = bb.attacksPerCycle,
                    min = 1,
                    max = 30,
                    onValueChange = { v -> onUpdateConfig { it.copy(builderBase = it.builderBase.copy(attacksPerCycle = v)) } },
                    modifier = Modifier.weight(1f),
                )
                IntNumberField(
                    label = if (bb.fastSurrenderMode) "Đầu hàng sau" else "Tối đa 1 trận",
                    value = if (bb.fastSurrenderMode) bb.fastSurrenderDelaySec else bb.maxBattleDurationSec,
                    min = 6,
                    max = 150,
                    suffix = "s",
                    onValueChange = { v ->
                        onUpdateConfig {
                            if (bb.fastSurrenderMode) {
                                it.copy(builderBase = it.builderBase.copy(fastSurrenderDelaySec = v))
                            } else {
                                it.copy(builderBase = it.builderBase.copy(maxBattleDurationSec = v))
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            SettingGroupLabel("Hướng thả quân:")
            SingleChoiceChipRow(
                options = listOf(
                    DeployEdge.NW to "NW",
                    DeployEdge.NE to "NE",
                    DeployEdge.SW to "SW",
                    DeployEdge.SE to "SE",
                ),
                selected = bb.deployEdge,
                onSelect = { e -> onUpdateConfig { it.copy(builderBase = it.builderBase.copy(deployEdge = e)) } },
            )
        }

        // 5. SESSION WATCHDOG & SAFETY (Collapsible — smart defaults already enabled!)
        ExpandableSectionCard(
            title = "Giữ phiên & Tự khôi phục",
            subtitle = "Tự mở lại game khi văng, tự bấm Tải lại và giữ màn hình thức",
            icon = Icons.Default.Shield,
            accentColor = ClashSky,
            badgeText = "An toàn",
            badgeColor = ClashSky,
            initiallyExpanded = false,
        ) {
            SettingSwitchRow(
                title = "Tự mở lại Clash of Clans khi bị văng",
                checked = safety.autoRelaunchGame,
                onCheckedChange = { v -> onUpdateConfig { it.copy(safety = it.safety.copy(autoRelaunchGame = v)) } },
            )
            SettingDivider()
            SettingSwitchRow(
                title = "Tự bấm Tải lại (Reload) khi mất mạng",
                checked = safety.autoReloadOnDisconnect,
                onCheckedChange = { v -> onUpdateConfig { it.copy(safety = it.safety.copy(autoReloadOnDisconnect = v)) } },
            )
            SettingDivider()
            SettingSwitchRow(
                title = "Giữ CPU thức khi treo máy (WakeLock)",
                checked = safety.keepScreenAwake,
                onCheckedChange = { v -> onUpdateConfig { it.copy(safety = it.safety.copy(keepScreenAwake = v)) } },
            )
            SettingDivider()
            SettingSwitchRow(
                title = "Tự bật 🌙 Màn hình đen tiết kiệm pin khi chạy Auto",
                subtitle = "Phủ đen OLED + hạ độ sáng 1% + chống chạm nhầm (chạm đúp 2 lần để mở lại)",
                checked = safety.autoBlackScreenOnStart,
                onCheckedChange = { v -> onUpdateConfig { it.copy(safety = it.safety.copy(autoBlackScreenOnStart = v)) } },
            )
            if (safety.autoBlackScreenOnStart) {
                Spacer(modifier = Modifier.height(6.dp))
                IntNumberField(
                    label = "Tự tắt tối màn hình sau",
                    value = safety.blackScreenAutoDelaySec,
                    min = 1,
                    max = 60,
                    suffix = "giây",
                    onValueChange = { v -> onUpdateConfig { it.copy(safety = it.safety.copy(blackScreenAutoDelaySec = v)) } },
                )
            }
            SettingDivider()
            SettingSwitchRow(
                title = "Hiện chữ trạng thái siêu mờ trên màn hình đen",
                subtitle = "Tự dịch chuyển mỗi 20s chống lưu ảnh OLED — tắt để đen tuyền 100% không sáng 1 pixel",
                checked = safety.blackScreenShowDimClock,
                onCheckedChange = { v -> onUpdateConfig { it.copy(safety = it.safety.copy(blackScreenShowDimClock = v)) } },
            )

            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IntNumberField(
                    label = "Độ lệch chạm",
                    value = safety.humanizeJitterPx,
                    min = 0,
                    max = 25,
                    suffix = "px",
                    onValueChange = { v -> onUpdateConfig { it.copy(safety = it.safety.copy(humanizeJitterPx = v)) } },
                    modifier = Modifier.weight(1f),
                )
                IntNumberField(
                    label = "Nghỉ khi Break",
                    value = safety.personalBreakPauseMinutes,
                    min = 1,
                    max = 60,
                    suffix = "phút",
                    onValueChange = { v -> onUpdateConfig { it.copy(safety = it.safety.copy(personalBreakPauseMinutes = v)) } },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            IntNumberField(
                label = "Số vòng Nhà Chính trước khi qua Builder Base",
                value = safety.homeCyclesBeforeBuilderBase,
                min = 1,
                max = 20,
                onValueChange = { v -> onUpdateConfig { it.copy(safety = it.safety.copy(homeCyclesBeforeBuilderBase = v)) } },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetectedGemQuestCard(
    item: GemQuestItem,
    isTopTarget: Boolean,
    isEnabledByUser: Boolean,
    onToggle: () -> Unit,
) {
    val accent = when {
        item.claimableNow -> ClashEmerald
        isTopTarget -> ClashGold
        item.isAutoActionable && isEnabledByUser -> ClashSky
        else -> TextSecondary
    }
    val containerColor = when {
        item.claimableNow -> Color(0xFF0E2918)
        isTopTarget -> Color(0xFF241E0E)
        else -> Color(0xFF151C24)
    }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(if (isTopTarget || item.claimableNow) 1.2.dp else 1.dp, accent.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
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
                        onCheckedChange = { onToggle() },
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
                    StatusPill(text = "Nhận ngay", color = ClashEmerald)
                } else if (isTopTarget) {
                    StatusPill(text = "Ưu tiên #1", color = ClashGold)
                }
                if (item.gemReward > 0) {
                    StatusPill(text = "+${item.gemReward} Gem", color = ClashEmerald)
                }
                StatusPill(
                    text = item.actionType.label,
                    color = if (item.isAutoActionable) ClashSky else TextSecondary,
                )
                StatusPill(
                    text = "${item.currentProgress}/${item.targetProgress} (${item.progressPercent}%)",
                    color = accent,
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { (item.progressPercent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = accent,
                trackColor = Color(0xFF232E3B),
            )
        }
    }
}
