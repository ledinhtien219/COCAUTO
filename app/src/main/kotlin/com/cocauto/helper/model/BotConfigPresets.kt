package com.cocauto.helper.model

/**
 * 1-tap scenario presets shown directly on the Dashboard so users can switch between
 * common farming / wall-dumping / maxing / gem-hunting setups without toggling 10+ switches across 4 tabs.
 */
enum class QuickPreset(
    val shortLabel: String,
    val description: String,
) {
    FARM_WALLS_ONLY(
        shortLabel = "🧱 Farm + Tường",
        description = "Chỉ đánh Làng Chính, thu mỏ & dồn hết Vàng/Dầu nâng Tường (giữ ≥ 1 Thợ rảnh, không đổi làng)",
    ),
    FARM_AND_MAX_BASE(
        shortLabel = "🏗️ Farm + Nâng Max",
        description = "Farm Làng Chính + nâng công trình ngắn nhất trước, chạy Lab, nâng Tường cuối & tự nhận Gem nền",
    ),
    FARM_SAVE_LOOT(
        shortLabel = "💰 Farm Tích Kho",
        description = "Chỉ đánh & thu mỏ tích đầy kho, tắt toàn bộ nâng công trình / Tường / Lab",
    ),
    QUEST_GEM_HUNTER(
        shortLabel = "💎 Cày Nhiệm vụ Gem",
        description = "Khóa mục tiêu #1, tự cày đúng chiến thuật từng mục & bấm nhận Gem miễn phí",
    ),
    BUILDER_BASE_FOCUS(
        shortLabel = "⛵ Nhà Thợ Xây",
        description = "Chỉ cày trận, thu mỏ & kích Tháp Đồng Hồ tại Căn cứ Thợ xây",
    ),
    ALTERNATE_BOTH_VILLAGES(
        shortLabel = "🔄 Farm 2 Làng",
        description = "Xen kẽ farm + nâng cấp Làng Chính và cày Căn cứ Thợ xây tự động",
    ),
}

/**
 * Simplified 1-tap focus selector for the Upgrade tab — shows only relevant controls for the chosen mode!
 */
enum class UpgradeFocusMode(
    val label: String,
    val subtitle: String,
) {
    WALLS_ONLY(
        label = "🧱 Chỉ nâng Tường",
        subtitle = "Dồn toàn bộ Vàng / Dầu nâng Tường khi có Thợ rảnh — tắt nâng công trình & Lab",
    ),
    FULL_AUTO(
        label = "🏗️ Nhà + Tường + Lab",
        subtitle = "Ưu tiên công trình trước, chạy Lab độc lập, còn dư Thợ & tài nguyên mới nâng Tường",
    ),
    BUILDINGS_AND_LAB(
        label = "🛠️ Chỉ Nhà + Lab",
        subtitle = "Chỉ nâng công trình & nghiên cứu Lab — không tiêu tài nguyên vào Tường",
    ),
    OFF(
        label = "⏸️ Tắt nâng cấp",
        subtitle = "Giữ nguyên 100% Vàng, Dầu, DE trong kho — chỉ farm tích trữ",
    ),
}

object BotConfigPresets {

    fun applyPreset(current: BotConfig, preset: QuickPreset): BotConfig = when (preset) {
        QuickPreset.FARM_WALLS_ONLY -> current.copy(
            runMode = BotRunMode.HOME_ONLY,
            homeFarm = current.homeFarm.copy(
                autoAttack = true,
                autoCollectResources = true,
                collectLootCart = true,
                stopWhenStorageFull = false,
            ),
            upgrade = current.upgrade.copy(
                onlyActWhenBuilderFree = true,
                autoUpgradeBuildings = false,
                autoBuildNewBuildings = false,
                autoUpgradeLab = false,
                autoUpgradeWalls = true,
                wallCurrencyMode = WallCurrencyMode.BOTH,
                wallGoldThreshold = current.upgrade.wallGoldThreshold.coerceAtMost(50_000L),
                wallElixirThreshold = current.upgrade.wallElixirThreshold.coerceAtMost(50_000L),
                maxWallsPerCycle = current.upgrade.maxWallsPerCycle.coerceAtLeast(15),
                reserveBuildersForWalls = 0,
                minKeepGold = 0L,
                minKeepElixir = 0L,
            ),
            questGem = current.questGem.copy(
                enabled = false,
                autoSwitchVillageForQuests = false,
            ),
            builderBase = current.builderBase.copy(
                enabled = false,
            ),
        )

        QuickPreset.FARM_AND_MAX_BASE -> current.copy(
            runMode = BotRunMode.HOME_ONLY,
            homeFarm = current.homeFarm.copy(
                autoAttack = true,
                autoCollectResources = true,
                collectLootCart = true,
                stopWhenStorageFull = false,
            ),
            upgrade = current.upgrade.copy(
                onlyActWhenBuilderFree = true,
                autoUpgradeBuildings = true,
                autoBuildNewBuildings = false,
                autoUpgradeWalls = true,
                autoUpgradeLab = true,
                upgradePriority = UpgradePriorityOrder.SHORTEST_TIME_FIRST,
                maxWallsPerCycle = current.upgrade.maxWallsPerCycle.coerceIn(5, 10),
            ),
            questGem = current.questGem.copy(
                enabled = true,
                autoClaimAchievements = true,
                autoClaimSeasonRewards = true,
                autoClearGemBox = true,
                autoSwitchVillageForQuests = false,
            ),
            builderBase = current.builderBase.copy(
                enabled = false,
            ),
        )

        QuickPreset.FARM_SAVE_LOOT -> current.copy(
            runMode = BotRunMode.HOME_ONLY,
            homeFarm = current.homeFarm.copy(
                autoAttack = true,
                autoCollectResources = true,
                collectLootCart = true,
                stopWhenStorageFull = true,
                fullStorageAction = FullStorageAction.STOP_BOT,
            ),
            upgrade = current.upgrade.copy(
                autoUpgradeBuildings = false,
                autoBuildNewBuildings = false,
                autoUpgradeWalls = false,
                autoUpgradeLab = false,
            ),
            questGem = current.questGem.copy(
                enabled = false,
                autoSwitchVillageForQuests = false,
            ),
            builderBase = current.builderBase.copy(
                enabled = false,
            ),
        )

        QuickPreset.QUEST_GEM_HUNTER -> current.copy(
            runMode = BotRunMode.QUEST_HUNTER,
            homeFarm = current.homeFarm.copy(
                autoAttack = true,
                autoCollectResources = true,
                collectLootCart = true,
            ),
            questGem = current.questGem.copy(
                enabled = true,
                sequentialMode = true,
                autoDetectQuests = true,
                autoClaimAchievements = true,
                autoClaimSeasonRewards = true,
                autoClearGemBox = true,
                autoSwitchVillageForQuests = true,
            ),
        )

        QuickPreset.BUILDER_BASE_FOCUS -> current.copy(
            runMode = BotRunMode.BUILDER_BASE_ONLY,
            builderBase = current.builderBase.copy(
                enabled = true,
            ),
        )

        QuickPreset.ALTERNATE_BOTH_VILLAGES -> current.copy(
            runMode = BotRunMode.ALTERNATE_BOTH,
            homeFarm = current.homeFarm.copy(
                autoAttack = true,
                autoCollectResources = true,
                collectLootCart = true,
            ),
            builderBase = current.builderBase.copy(
                enabled = true,
            ),
            upgrade = current.upgrade.copy(
                onlyActWhenBuilderFree = true,
                autoUpgradeBuildings = true,
                autoUpgradeWalls = true,
                autoUpgradeLab = true,
            ),
            questGem = current.questGem.copy(
                enabled = true,
                autoClaimAchievements = true,
                autoClaimSeasonRewards = true,
                autoClearGemBox = true,
            ),
        )
    }

    fun detectActivePreset(config: BotConfig): QuickPreset? {
        val upMode = detectUpgradeFocusMode(config.upgrade)
        return when (config.runMode) {
            BotRunMode.QUEST_HUNTER -> QuickPreset.QUEST_GEM_HUNTER
            BotRunMode.BUILDER_BASE_ONLY -> QuickPreset.BUILDER_BASE_FOCUS
            BotRunMode.ALTERNATE_BOTH -> QuickPreset.ALTERNATE_BOTH_VILLAGES
            BotRunMode.HOME_ONLY -> when {
                config.homeFarm.autoAttack &&
                    upMode == UpgradeFocusMode.WALLS_ONLY &&
                    !config.questGem.autoSwitchVillageForQuests -> QuickPreset.FARM_WALLS_ONLY

                config.homeFarm.autoAttack &&
                    upMode == UpgradeFocusMode.OFF &&
                    !config.questGem.autoSwitchVillageForQuests -> QuickPreset.FARM_SAVE_LOOT

                config.homeFarm.autoAttack &&
                    upMode == UpgradeFocusMode.FULL_AUTO &&
                    !config.questGem.autoSwitchVillageForQuests -> QuickPreset.FARM_AND_MAX_BASE

                else -> null
            }
        }
    }

    fun detectUpgradeFocusMode(upgrade: AutoUpgradeConfig): UpgradeFocusMode {
        val anyBuilding = upgrade.autoUpgradeBuildings || upgrade.autoBuildNewBuildings
        return when {
            upgrade.autoUpgradeWalls && !anyBuilding && !upgrade.autoUpgradeLab -> UpgradeFocusMode.WALLS_ONLY
            !upgrade.autoUpgradeWalls && !anyBuilding && !upgrade.autoUpgradeLab -> UpgradeFocusMode.OFF
            !upgrade.autoUpgradeWalls && (anyBuilding || upgrade.autoUpgradeLab) -> UpgradeFocusMode.BUILDINGS_AND_LAB
            else -> UpgradeFocusMode.FULL_AUTO
        }
    }

    fun applyUpgradeFocusMode(current: AutoUpgradeConfig, mode: UpgradeFocusMode): AutoUpgradeConfig = when (mode) {
        UpgradeFocusMode.WALLS_ONLY -> current.copy(
            onlyActWhenBuilderFree = true,
            autoUpgradeBuildings = false,
            autoBuildNewBuildings = false,
            autoUpgradeLab = false,
            autoUpgradeWalls = true,
            wallGoldThreshold = current.wallGoldThreshold.coerceAtMost(50_000L),
            wallElixirThreshold = current.wallElixirThreshold.coerceAtMost(50_000L),
            maxWallsPerCycle = current.maxWallsPerCycle.coerceAtLeast(15),
            reserveBuildersForWalls = 0,
            minKeepGold = 0L,
            minKeepElixir = 0L,
        )

        UpgradeFocusMode.FULL_AUTO -> current.copy(
            onlyActWhenBuilderFree = true,
            autoUpgradeBuildings = true,
            autoUpgradeWalls = true,
            autoUpgradeLab = true,
        )

        UpgradeFocusMode.BUILDINGS_AND_LAB -> current.copy(
            onlyActWhenBuilderFree = true,
            autoUpgradeBuildings = true,
            autoUpgradeWalls = false,
            autoUpgradeLab = true,
        )

        UpgradeFocusMode.OFF -> current.copy(
            autoUpgradeBuildings = false,
            autoBuildNewBuildings = false,
            autoUpgradeWalls = false,
            autoUpgradeLab = false,
        )
    }

    fun upgradeStatusPillText(upgrade: AutoUpgradeConfig): String = when (detectUpgradeFocusMode(upgrade)) {
        UpgradeFocusMode.WALLS_ONLY -> when (upgrade.wallCurrencyMode) {
            WallCurrencyMode.BOTH -> "🧱 Chỉ nâng Tường"
            WallCurrencyMode.GOLD_ONLY -> "🧱 Tường (Vàng)"
            WallCurrencyMode.ELIXIR_ONLY -> "🧱 Tường (Dầu)"
        }
        UpgradeFocusMode.OFF -> "Không nâng cấp"
        UpgradeFocusMode.BUILDINGS_AND_LAB -> when {
            upgrade.autoUpgradeBuildings && upgrade.autoUpgradeLab -> "Nhà + Lab"
            upgrade.autoUpgradeLab -> "Chỉ Lab"
            else -> "Chỉ nâng Nhà"
        }
        UpgradeFocusMode.FULL_AUTO -> when (upgrade.upgradePriority) {
            UpgradePriorityOrder.SHORTEST_TIME_FIRST -> "Ngắn → Tường"
            UpgradePriorityOrder.CHEAPEST_FIRST -> "Rẻ → Tường"
            UpgradePriorityOrder.MOST_EXPENSIVE_FIRST -> "Đắt → Tường"
            UpgradePriorityOrder.TOP_OF_LIST -> "Nhà → Tường"
        }
    }

    fun activeScenarioSummary(config: BotConfig): String {
        val activePreset = detectActivePreset(config)
        if (activePreset != null) return activePreset.description
        val parts = mutableListOf<String>()
        when (config.runMode) {
            BotRunMode.HOME_ONLY -> parts.add(if (config.homeFarm.autoAttack) "Farm Làng Chính" else "Thu mỏ Làng Chính (tắt đánh)")
            BotRunMode.BUILDER_BASE_ONLY -> parts.add("Đánh Căn cứ Thợ xây")
            BotRunMode.ALTERNATE_BOTH -> parts.add("Xen kẽ Làng Chính & Thợ xây")
            BotRunMode.QUEST_HUNTER -> parts.add("Cày Nhiệm vụ nhận Gem từng mục 1")
        }
        parts.add(upgradeStatusPillText(config.upgrade))
        if (config.questGem.enabled && config.runMode != BotRunMode.QUEST_HUNTER) {
            parts.add(if (config.questGem.autoSwitchVillageForQuests) "Gem (có đổi làng)" else "Nhận Gem nền")
        }
        return parts.joinToString(" • ")
    }
}
