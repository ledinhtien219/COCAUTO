package com.cocauto.helper.engine

import com.cocauto.helper.model.GemQuestActionType
import com.cocauto.helper.model.GemQuestItem
import com.cocauto.helper.model.HomeFarmConfig
import com.cocauto.helper.model.LootMatchMode
import com.cocauto.helper.model.QuestGemConfig
import com.cocauto.helper.model.QuestPriorityMode
import com.cocauto.helper.vision.ResourceParser

/**
 * Pure-Kotlin sequential queue planner & tactical adapter for detected Gem Quests.
 *
 * Supports true one-by-one completion ("hoàn thành từng mục 1"):
 * 1. Instant claimable-now quests first (grab free Gems immediately!)
 * 2. User-pinned quest ([QuestGemConfig.pinnedQuestId]) locked at #1 until completed
 * 3. Custom manual queue order ([QuestGemConfig.customQuestOrder]) when user reorders items
 * 4. Automatic ranking by [QuestGemConfig.questPriorityMode] (Closest %, Highest Gem, Fewest Remaining)
 * 5. Smart temporary cooldown handling so blocked missions (e.g. 0 obstacles left on map, 0 free builders)
 *    step aside cleanly while the bot completes the next ready mission in the queue!
 */
object GemQuestPlanner {

    fun isQuestEnabledForAuto(quest: GemQuestItem, config: QuestGemConfig): Boolean {
        if (!config.enabled || !config.autoDetectQuests) return false
        if (!quest.isAutoActionable) return false
        if (quest.id in config.disabledQuestIds) return false
        if (quest.actionType !in config.enabledActionTypes) return false
        if (quest.actionType == GemQuestActionType.CLEAR_OBSTACLES && !config.autoClearObstacles) return false
        return true
    }

    fun isQuestOnCooldown(
        questId: String,
        cooldownUntilMs: Map<String, Long>,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val until = cooldownUntilMs[questId] ?: return false
        return until > nowMs
    }

    /**
     * Ranks ALL detected quests for UI display and sequential queue execution:
     * 1. Claimable-now quests first
     * 2. Ready (non-cooldown) enabled auto-actionable quests:
     *    - Pinned quest first (if enabled & not on cooldown)
     *    - Custom queue order index next (if present in [QuestGemConfig.customQuestOrder])
     *    - Selected [QuestPriorityMode] comparator thereafter
     * 3. Enabled auto-actionable quests temporarily waiting on cooldown
     * 4. Disabled auto-actionable quests
     * 5. Manual / Clan-only quests at the bottom
     */
    fun rankQuests(
        quests: List<GemQuestItem>,
        config: QuestGemConfig,
        cooldownUntilMs: Map<String, Long> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
    ): List<GemQuestItem> {
        val orderIndex = config.customQuestOrder
            .withIndex()
            .associate { (idx, id) -> id to idx }

        val fallbackComparator = when (config.questPriorityMode) {
            QuestPriorityMode.CLOSEST_TO_COMPLETION -> compareByDescending<GemQuestItem> { it.progressPercent }
                .thenByDescending { it.gemReward }
                .thenBy { it.remaining }

            QuestPriorityMode.HIGHEST_GEM_REWARD -> compareByDescending<GemQuestItem> { it.gemReward }
                .thenByDescending { it.progressPercent }
                .thenBy { it.remaining }

            QuestPriorityMode.FEWEST_REMAINING -> compareBy<GemQuestItem> { it.remaining }
                .thenByDescending { it.gemReward }
                .thenByDescending { it.progressPercent }
        }

        val pinnedId = config.pinnedQuestId

        return quests.sortedWith(
            compareByDescending<GemQuestItem> { it.claimableNow }
                .thenByDescending { isQuestEnabledForAuto(it, config) && !isQuestOnCooldown(it.id, cooldownUntilMs, nowMs) }
                .thenByDescending { it.id == pinnedId && pinnedId.isNotBlank() && isQuestEnabledForAuto(it, config) }
                .thenBy { orderIndex[it.id] ?: Int.MAX_VALUE }
                .thenByDescending { isQuestEnabledForAuto(it, config) }
                .thenByDescending { it.isAutoActionable }
                .then(fallbackComparator),
        )
    }

    /**
     * Selects the single #1 ready auto-actionable quest for the bot to focus on right now
     * (excluding already-claimable ones and temporarily cooled-down ones).
     */
    fun pickActiveTarget(
        quests: List<GemQuestItem>,
        config: QuestGemConfig,
        cooldownUntilMs: Map<String, Long> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
    ): GemQuestItem? {
        if (!config.enabled || !config.autoDetectQuests) return null
        return rankQuests(quests, config, cooldownUntilMs, nowMs).firstOrNull { quest ->
            !quest.claimableNow &&
                isQuestEnabledForAuto(quest, config) &&
                !isQuestOnCooldown(quest.id, cooldownUntilMs, nowMs)
        }
    }

    /**
     * Returns true when the active Gem quest is a Home Village battle objective that is
     * nearly complete (e.g. >= 75% or <= 5 remaining), allowing HomeFarmEngine to finish it swiftly.
     */
    fun shouldBoostHomeAttack(
        activeTarget: GemQuestItem?,
        config: QuestGemConfig,
    ): Boolean {
        if (!config.enabled || !config.autoDetectQuests || !config.boostNearCompleteHomeQuests) return false
        val target = activeTarget ?: return false
        if (!target.actionType.isHomeBattleFamily || target.claimableNow) return false
        val pctGate = config.nearCompleteThresholdPercent.coerceIn(50, 99)
        return target.progressPercent >= pctGate || target.remaining in 1L..5L
    }

    /**
     * Returns true when the #1 active Gem quest lives in Builder Base and cross-village hunting is enabled.
     */
    fun shouldSwitchToBuilderBase(
        activeTarget: GemQuestItem?,
        config: QuestGemConfig,
    ): Boolean {
        if (!config.enabled || !config.autoDetectQuests || !config.autoSwitchVillageForQuests) return false
        val target = activeTarget ?: return false
        return !target.claimableNow && target.actionType == GemQuestActionType.BUILDER_BATTLE
    }

    /**
     * Returns true when a Builder Base achievement requires real destruction / stars / trophies
     * so BuilderBaseFarmEngine should NOT fast-surrender prematurely during that quest!
     */
    fun needsFullDestructionBuilderAttack(activeTarget: GemQuestItem?): Boolean {
        val target = activeTarget ?: return false
        if (target.actionType != GemQuestActionType.BUILDER_BATTLE) return false
        val norm = ResourceParser.normalizeForMatch("${target.title} ${target.description}")
        return norm.contains("pha huy") ||
            norm.contains("destroy") ||
            norm.contains("sao") ||
            norm.contains("star") ||
            norm.contains("cup") ||
            norm.contains("troph") ||
            norm.contains("chien tich") ||
            norm.contains("thang") ||
            norm.contains("win") ||
            norm.contains("hoi truong") ||
            norm.contains("builder hall")
    }

    /**
     * Returns how many Builder Base battles to run during a quest-driven visit (1..4).
     */
    fun recommendedBuilderRounds(activeTarget: GemQuestItem?, recheckEveryActions: Int = 3): Int {
        val cap = recheckEveryActions.coerceIn(1, 5).toLong()
        val rem = activeTarget?.remaining ?: 1L
        return rem.coerceIn(1L, cap).toInt()
    }

    /**
     * Builds a tailored [HomeFarmConfig] tuned specifically to finish [activeTarget] fastest!
     * - HOME_LOOT_DARK_ELIXIR ("Anh hùng Trộm cướp"): searches for bases with >= darkElixirQuestMinLoot DE!
     * - HOME_LOOT_GOLD ("Cướp vàng"): prioritizes bases with >= goldElixirQuestMinLoot Gold!
     * - HOME_LOOT_ELIXIR ("Hành trình kiếm Tiên dược"): prioritizes bases with >= goldElixirQuestMinLoot Elixir!
     * - HOME_BATTLE / COLLECT_TREASURY / SEASON_POINTS: disables early surrender so battles earn max stars & destruction!
     */
    fun buildTailoredHomeFarmConfig(
        base: HomeFarmConfig,
        questConfig: QuestGemConfig,
        activeTarget: GemQuestItem?,
        isQuestHunterMode: Boolean,
    ): Pair<HomeFarmConfig, String?> {
        val target = activeTarget ?: return base to null
        if (!questConfig.enabled || !questConfig.autoDetectQuests) return base to null

        return when (target.actionType) {
            GemQuestActionType.HOME_LOOT_DARK_ELIXIR -> {
                val minDe = questConfig.darkElixirQuestMinLoot.coerceAtLeast(100L)
                if (isQuestHunterMode || !base.attackWhenArmyReady) {
                    val tuned = base.copy(
                        attackWhenArmyReady = false,
                        lootMatchMode = LootMatchMode.ALL_MATCH,
                        minGold = 0L,
                        minElixir = 0L,
                        minDarkElixir = minDe,
                        maxNextCount = base.maxNextCount.coerceIn(1, 14),
                        attackWhenMaxNextReached = true,
                        earlySurrenderWhenTroopsEmpty = false,
                    )
                    tuned to "Lọc nhà có ≥ $minDe Hắc Tiên dược cho '${target.title}'"
                } else {
                    base.copy(earlySurrenderWhenTroopsEmpty = false) to null
                }
            }

            GemQuestActionType.HOME_LOOT_GOLD -> {
                val minGold = questConfig.goldElixirQuestMinLoot.coerceAtLeast(30_000L)
                if (isQuestHunterMode || !base.attackWhenArmyReady) {
                    val tuned = base.copy(
                        attackWhenArmyReady = false,
                        lootMatchMode = LootMatchMode.ALL_MATCH,
                        minGold = minGold,
                        minElixir = 0L,
                        minDarkElixir = 0L,
                        maxNextCount = base.maxNextCount.coerceIn(1, 12),
                        attackWhenMaxNextReached = true,
                    )
                    tuned to "Lọc nhà có ≥ ${minGold / 1_000L}K Vàng cho '${target.title}'"
                } else {
                    base to null
                }
            }

            GemQuestActionType.HOME_LOOT_ELIXIR -> {
                val minElixir = questConfig.goldElixirQuestMinLoot.coerceAtLeast(30_000L)
                if (isQuestHunterMode || !base.attackWhenArmyReady) {
                    val tuned = base.copy(
                        attackWhenArmyReady = false,
                        lootMatchMode = LootMatchMode.ALL_MATCH,
                        minGold = 0L,
                        minElixir = minElixir,
                        minDarkElixir = 0L,
                        maxNextCount = base.maxNextCount.coerceIn(1, 12),
                        attackWhenMaxNextReached = true,
                    )
                    tuned to "Lọc nhà có ≥ ${minElixir / 1_000L}K Tiên dược cho '${target.title}'"
                } else {
                    base to null
                }
            }

            GemQuestActionType.HOME_BATTLE,
            GemQuestActionType.COLLECT_TREASURY,
            GemQuestActionType.SEASON_POINTS,
            -> {
                val boost = isQuestHunterMode || shouldBoostHomeAttack(target, questConfig)
                if (boost) {
                    val tuned = base.copy(
                        minGold = (base.minGold / 2L).coerceAtLeast(0L),
                        minElixir = (base.minElixir / 2L).coerceAtLeast(0L),
                        minDarkElixir = (base.minDarkElixir / 2L).coerceAtLeast(0L),
                        minCombinedGoldElixir = (base.minCombinedGoldElixir / 2L).coerceAtLeast(0L),
                        maxNextCount = base.maxNextCount.coerceIn(1, 8),
                        attackWhenMaxNextReached = true,
                        earlySurrenderWhenTroopsEmpty = false,
                    )
                    tuned to "Đánh trọn trận lấy sao & phá công trình cho '${target.title}'"
                } else {
                    base to null
                }
            }

            else -> base to null
        }
    }
}
