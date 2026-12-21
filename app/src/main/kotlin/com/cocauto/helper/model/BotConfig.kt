package com.cocauto.helper.model

import kotlinx.serialization.Serializable

@Serializable
enum class BotRunMode {
    HOME_ONLY,
    BUILDER_BASE_ONLY,
    ALTERNATE_BOTH,
    QUEST_HUNTER,
}

@Serializable
enum class LootMatchMode {
    ALL_MATCH,
    ANY_MATCH,
    COMBINED_SUM,
}

@Serializable
enum class DeployStrategyType {
    FOUR_SIDES_SURROUND,
    FOCUSED_DIRECTION,
    PACED_WAVES,
}

@Serializable
enum class DeployEdge {
    NW,
    NE,
    SW,
    SE,
}

@Serializable
enum class WallCurrencyMode {
    GOLD_ONLY,
    ELIXIR_ONLY,
    BOTH,
}

@Serializable
enum class UpgradePriorityOrder {
    SHORTEST_TIME_FIRST,
    CHEAPEST_FIRST,
    MOST_EXPENSIVE_FIRST,
    TOP_OF_LIST,
}

@Serializable
enum class FullStorageCondition {
    GOLD_AND_ELIXIR,
    GOLD_OR_ELIXIR,
    ALL_INCLUDING_DE,
}

@Serializable
enum class FullStorageAction {
    PAUSE_WAIT_BUILDER,
    STOP_BOT,
}

@Serializable
data class HomeFarmConfig(
    val autoCollectResources: Boolean = true,
    val collectLootCart: Boolean = true,
    val autoAttack: Boolean = true,
    val attackWhenArmyReady: Boolean = true,
    val minGold: Long = 100_000L,
    val minElixir: Long = 100_000L,
    val minDarkElixir: Long = 0L,
    val minCombinedGoldElixir: Long = 200_000L,
    val lootMatchMode: LootMatchMode = LootMatchMode.COMBINED_SUM,
    val maxNextCount: Int = 25,
    val attackWhenMaxNextReached: Boolean = false,
    val deployStrategy: DeployStrategyType = DeployStrategyType.FOUR_SIDES_SURROUND,
    val focusedEdges: Set<DeployEdge> = setOf(DeployEdge.NW, DeployEdge.NE),
    val troopSlotCount: Int = 4,
    val heroSlotIndices: Set<Int> = setOf(5, 6, 7, 8),
    val spellSlotIndices: Set<Int> = setOf(9, 10),
    val triggerHeroAbilityAfterSec: Int = 8,
    val skipEmptySlots: Boolean = true,
    val deployWaveCount: Int = 3,
    val waveDelayMs: Long = 2_200L,
    val tapsPerPoint: Int = 3,
    val maxBattleDurationSec: Int = 115,
    val earlySurrenderWhenTroopsEmpty: Boolean = false,
    val earlySurrenderWaitSec: Int = 25,
    val postBattleCooldownSec: Int = 0,
    val stopWhenStorageFull: Boolean = false,
    val fullStorageCondition: FullStorageCondition = FullStorageCondition.GOLD_AND_ELIXIR,
    val fullStorageAction: FullStorageAction = FullStorageAction.PAUSE_WAIT_BUILDER,
    val fullStorageFillPercent: Int = 95,
    val fullStorageGoldCap: Long = 0L,
    val fullStorageElixirCap: Long = 0L,
    val fullStorageDarkElixirCap: Long = 0L,
    val fullStorageRecheckMinutes: Int = 5,
)

@Serializable
data class BuilderBaseConfig(
    val enabled: Boolean = false,
    val collectResources: Boolean = true,
    val activateClockTower: Boolean = true,
    val attacksPerCycle: Int = 3,
    val fastSurrenderMode: Boolean = true,
    val fastSurrenderDelaySec: Int = 12,
    val heroAbilitySpamIntervalSec: Int = 4,
    val deployEdge: DeployEdge = DeployEdge.NW,
    val troopSlotCount: Int = 6,
    val maxBattleDurationSec: Int = 75,
)

@Serializable
data class AutoUpgradeConfig(
    val minKeepGold: Long = 10_000L,
    val minKeepElixir: Long = 10_000L,
    val minKeepDarkElixir: Long = 0L,
    val onlyActWhenBuilderFree: Boolean = true,
    val autoBuildNewBuildings: Boolean = true,
    val prioritizeNewBuildingsFirst: Boolean = false,
    val autoUpgradeBuildings: Boolean = true,
    val reserveBuildersForWalls: Int = 0,
    val upgradePriority: UpgradePriorityOrder = UpgradePriorityOrder.SHORTEST_TIME_FIRST,
    val skipBuildingKeywords: List<String> = listOf(
        "Town Hall",
        "Nhà Chính",
        "Wall",
        "Tường",
        "Lều Thợ xây",
        "Builder's Hut",
    ),
    val autoUpgradeWalls: Boolean = true,
    val wallGoldThreshold: Long = 50_000L,
    val wallElixirThreshold: Long = 50_000L,
    val wallCurrencyMode: WallCurrencyMode = WallCurrencyMode.BOTH,
    val maxWallsPerCycle: Int = 5,
    val autoUpgradeLab: Boolean = true,
    val labCheckIntervalMinutes: Int = 20,
    val labPreferDarkElixir: Boolean = false,
    val skipLabKeywords: List<String> = emptyList(),
)

@Serializable
data class SessionSafetyConfig(
    val autoCalibrateScreen: Boolean = true,
    val autoRelaunchGame: Boolean = true,
    val autoReloadOnDisconnect: Boolean = true,
    val keepScreenAwake: Boolean = true,
    val autoBlackScreenOnStart: Boolean = false,
    val blackScreenAutoDelaySec: Int = 5,
    val blackScreenShowDimClock: Boolean = true,
    val humanizeJitterPx: Int = 8,
    val actionDelayMinMs: Long = 65L,
    val actionDelayMaxMs: Long = 130L,
    val personalBreakPauseMinutes: Int = 15,
    val homeCyclesBeforeBuilderBase: Int = 2,
)

@Serializable
enum class ControlBackendMode(val label: String) {
    AUTO_ADB("Tự động ADB (Wi-Fi & 4G)"),
    LOCAL_ADB_TCP("ADB 127.0.0.1:5555 (4G/Wi-Fi)"),
    SHIZUKU_ADB("Shizuku (ADB trên máy)"),
    PC_HTTP_ADB("ADB Cầu nối PC"),
    ACCESSIBILITY_LEGACY("Trợ năng (Cũ)"),
}

@Serializable
data class BridgeConfig(
    val mode: ControlBackendMode = ControlBackendMode.AUTO_ADB,
    val autoConnectOnLaunch: Boolean = true,
    val autoReconnectOnNetworkChange: Boolean = true,
    val adbTcpHost: String = "127.0.0.1",
    val adbTcpPort: Int = 5555,
    val pcBridgeUrl: String = "http://127.0.0.1:8085",
)

@Serializable
data class UpdateConfig(
    val autoCheckOnStartup: Boolean = true,
    val autoDownloadWhenAvailable: Boolean = false,
    val updateSourceUrl: String = DEFAULT_UPDATE_SOURCE,
) {
    companion object {
        const val DEFAULT_UPDATE_SOURCE = "ledinhtien219/COCAUTO"
    }
}

@Serializable
enum class QuestPriorityMode(val label: String) {
    CLOSEST_TO_COMPLETION("Gần xong nhất (%)"),
    HIGHEST_GEM_REWARD("Nhiều Gem nhất"),
    FEWEST_REMAINING("Ít lượt thiếu nhất"),
}

@Serializable
enum class GemQuestSource(val label: String) {
    HOME_ACHIEVEMENT("Thành tích Làng Chính"),
    BUILDER_ACHIEVEMENT("Thành tích Thợ xây"),
    SEASON_CHALLENGE("Thử thách Mùa"),
}

@Serializable
enum class GemQuestActionType(
    val label: String,
    val strategyHint: String,
) {
    HOME_BATTLE("Đánh Làng Chính", "Đánh hết trận Làng Chính lấy sao, cúp & phá công trình"),
    HOME_LOOT_GOLD("Cướp Vàng", "Ưu tiên tìm nhà nhiều Vàng để cướp nhanh"),
    HOME_LOOT_ELIXIR("Cướp Tiên dược", "Ưu tiên tìm nhà nhiều Tiên dược để cướp nhanh"),
    HOME_LOOT_DARK_ELIXIR("Cướp Hắc Tiên dược", "Ưu tiên tìm nhà có Hắc Tiên dược (DE) để đánh"),
    CLEAR_OBSTACLES("Dọn cây / đá", "Tự dọn cây thường, bụi, nấm, đá (bảo vệ vật phẩm sự kiện)"),
    COLLECT_TREASURY("Thu Ngân khố", "Thu vàng Ngân khố Hội Thành + đánh lấy Phần thưởng Sao"),
    SEASON_POINTS("Thử thách Mùa", "Tự chạy các nhiệm vụ Mùa giải & nhận thưởng miễn phí"),
    COLLECT_RESOURCES("Thu mỏ tài nguyên", "Thu hoạch Mỏ Vàng, Máy hút Dầu & Giàn khoan DE"),
    BUILDER_BATTLE("Đánh Thợ xây", "Tự sang Căn cứ Thợ xây đánh hoàn thành mốc"),
    UPGRADE_BUILDING("Nâng công trình", "Farm tài nguyên & tự nâng công trình khi có Thợ rảnh"),
    MANUAL_ONLY("Hội / Thủ công", "Yêu cầu Hội chiến / Viện trợ / Phòng thủ — Bot không tự làm"),
    ;

    val isHomeBattleFamily: Boolean
        get() = this == HOME_BATTLE ||
            this == HOME_LOOT_GOLD ||
            this == HOME_LOOT_ELIXIR ||
            this == HOME_LOOT_DARK_ELIXIR

    companion object {
        val ALL_AUTO_ACTIONABLE: Set<GemQuestActionType> = setOf(
            HOME_BATTLE,
            HOME_LOOT_GOLD,
            HOME_LOOT_ELIXIR,
            HOME_LOOT_DARK_ELIXIR,
            CLEAR_OBSTACLES,
            COLLECT_TREASURY,
            SEASON_POINTS,
            COLLECT_RESOURCES,
            BUILDER_BATTLE,
            UPGRADE_BUILDING,
        )
    }
}

@Serializable
data class GemQuestItem(
    val id: String,
    val title: String,
    val description: String = "",
    val source: GemQuestSource = GemQuestSource.HOME_ACHIEVEMENT,
    val actionType: GemQuestActionType = GemQuestActionType.MANUAL_ONLY,
    val currentProgress: Long = 0L,
    val targetProgress: Long = 1L,
    val gemReward: Int = 0,
    val claimableNow: Boolean = false,
    val lastSeenAtMs: Long = 0L,
) {
    val remaining: Long get() = (targetProgress - currentProgress).coerceAtLeast(0L)
    val progressPercent: Int
        get() = when {
            claimableNow -> 100
            targetProgress <= 0L -> 0
            else -> ((currentProgress * 100L) / targetProgress).toInt().coerceIn(0, 100)
        }
    val isAutoActionable: Boolean get() = actionType != GemQuestActionType.MANUAL_ONLY
}

@Serializable
data class QuestGemConfig(
    val enabled: Boolean = true,
    val sequentialMode: Boolean = true,
    val pinnedQuestId: String = "",
    val customQuestOrder: List<String> = emptyList(),
    val recheckEveryActions: Int = 3,
    val autoClaimAchievements: Boolean = true,
    val autoClaimSeasonRewards: Boolean = true,
    val autoConvertFullRewardsToGems: Boolean = true,
    val autoClearGemBox: Boolean = true,
    val autoDetectQuests: Boolean = true,
    val scanBuilderAchievements: Boolean = true,
    val scanSeasonChallengesTab: Boolean = true,
    val questPriorityMode: QuestPriorityMode = QuestPriorityMode.CLOSEST_TO_COMPLETION,
    val enabledActionTypes: Set<GemQuestActionType> = GemQuestActionType.ALL_AUTO_ACTIONABLE,
    val disabledQuestIds: Set<String> = emptySet(),
    val autoClearObstacles: Boolean = true,
    val autoClearBuilderBaseObstacles: Boolean = true,
    val maxObstacleClearCost: Long = 10_000L,
    val maxObstaclesPerCycle: Int = 3,
    val darkElixirQuestMinLoot: Long = 500L,
    val goldElixirQuestMinLoot: Long = 150_000L,
    val autoSwitchVillageForQuests: Boolean = true,
    val boostNearCompleteHomeQuests: Boolean = true,
    val nearCompleteThresholdPercent: Int = 75,
    val checkIntervalMinutes: Int = 10,
)

@Serializable
data class BotConfig(
    val runMode: BotRunMode = BotRunMode.HOME_ONLY,
    val bridge: BridgeConfig = BridgeConfig(),
    val homeFarm: HomeFarmConfig = HomeFarmConfig(),
    val builderBase: BuilderBaseConfig = BuilderBaseConfig(),
    val upgrade: AutoUpgradeConfig = AutoUpgradeConfig(),
    val questGem: QuestGemConfig = QuestGemConfig(),
    val safety: SessionSafetyConfig = SessionSafetyConfig(),
    val update: UpdateConfig = UpdateConfig(),
)
