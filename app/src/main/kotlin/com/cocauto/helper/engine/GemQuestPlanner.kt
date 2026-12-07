package com.cocauto.helper.engine

import com.cocauto.helper.model.GemQuestActionType
import com.cocauto.helper.model.GemQuestItem
import com.cocauto.helper.model.QuestGemConfig
import com.cocauto.helper.model.QuestPriorityMode

/**
 * Pure-Kotlin priority ranker & execution planner for detected Gem Quests.
 * Respects user customization:
 * - Priority mode (Closest-to-Completion % default, Highest Gem Reward, or Fewest Remaining)
 * - Enabled action categories (Home Battle, Builder Battle, Obstacle Clearing, Resource Collect)
 * - Per-quest enable/disable switches ([QuestGemConfig.disabledQuestIds])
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

    /**
     * Ranks ALL detected quests for display in the UI and target selection:
     * 1. Claimable-now quests first (instant free Gems!)
     * 2. Enabled auto-actionable quests sorted by [QuestGemConfig.questPriorityMode]
     * 3. Disabled actionable quests
     * 4. Manual / Clan-only quests at the bottom (still visible to the user for reference!)
     */
    fun rankQuests(
        quests: List<GemQuestItem>,
        config: QuestGemConfig,
    ): List<GemQuestItem> {
        val comparator = when (config.questPriorityMode) {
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

        return quests.sortedWith(
            compareByDescending<GemQuestItem> { it.claimableNow }
                .thenByDescending { isQuestEnabledForAuto(it, config) }
                .thenByDescending { it.isAutoActionable }
                .then(comparator),
        )
    }

    /**
     * Selects the single #1 active auto-actionable quest for the bot to focus on next
     * (excluding already-claimable ones, which are claimed directly).
     */
    fun pickActiveTarget(
        quests: List<GemQuestItem>,
        config: QuestGemConfig,
    ): GemQuestItem? {
        if (!config.enabled || !config.autoDetectQuests) return null
        return rankQuests(quests, config).firstOrNull { quest ->
            !quest.claimableNow && isQuestEnabledForAuto(quest, config)
        }
    }

    /**
     * Returns true when the #1 active Gem quest is a Home Village battle objective that is
     * nearly complete (e.g. >= 75% or <= 5 remaining), allowing HomeFarmEngine to finish it swiftly!
     */
    fun shouldBoostHomeAttack(
        activeTarget: GemQuestItem?,
        config: QuestGemConfig,
    ): Boolean {
        if (!config.enabled || !config.autoDetectQuests || !config.boostNearCompleteHomeQuests) return false
        val target = activeTarget ?: return false
        if (target.actionType != GemQuestActionType.HOME_BATTLE || target.claimableNow) return false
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
     * Returns how many Builder Base battles to run during a quest-driven visit (1..3).
     */
    fun recommendedBuilderRounds(activeTarget: GemQuestItem?): Int {
        val rem = activeTarget?.remaining ?: 1L
        return rem.coerceIn(1L, 3L).toInt()
    }
}
