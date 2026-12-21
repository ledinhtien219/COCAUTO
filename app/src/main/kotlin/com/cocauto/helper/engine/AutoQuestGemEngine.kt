package com.cocauto.helper.engine

import com.cocauto.helper.data.ConfigStorage
import com.cocauto.helper.model.BotStateStore
import com.cocauto.helper.model.BuilderStatus
import com.cocauto.helper.model.CurrencyType
import com.cocauto.helper.model.GameScreenState
import com.cocauto.helper.model.GemQuestActionType
import com.cocauto.helper.model.GemQuestItem
import com.cocauto.helper.model.GemQuestSource
import com.cocauto.helper.model.LogLevel
import com.cocauto.helper.model.NormPoint
import com.cocauto.helper.model.NormRect
import com.cocauto.helper.vision.GemQuestParser
import com.cocauto.helper.vision.ImageAnalyzer
import com.cocauto.helper.vision.ResourceParser

/**
 * Complete Sequential FREE Gem & Achievement Automation Engine ("Hoàn thành từng mục 1"):
 * 1. Full-scroll Achievement & Season Challenge Radar: scans ENTIRE Làng Chính (up to 20 pages),
 *    Căn cứ Thợ xây (up to 10 pages), and Thử thách Mùa tabs via wide non-clipping ROIs.
 * 2. Instant FREE Reward Claiming: taps every verified green "Nhận thưởng" / "Claim" button
 *    (strictly rejecting Gold Pass / paid rows) & converts overflow items to Gems if enabled.
 * 3. Tailored Per-Quest Playbooks:
 *    - CLEAR_OBSTACLES ("Gọn gàng và Sạch sẽ"): clears Gem Box + regular trees/bushes/rocks across
 *      Home Village & optionally Builder Base, strictly protecting seasonal/event obstacles.
 *    - COLLECT_TREASURY ("Thủ quỹ"): opens Clan Castle -> Ngân khố -> Thu thập + farms Star Bonus.
 *    - HOME_LOOT_DARK_ELIXIR / GOLD / ELIXIR ("Anh hùng Trộm cướp", "Cướp vàng", ...): tunes enemy
 *      search filter directly to the required resource.
 *    - HOME_BATTLE / BUILDER_BATTLE / SEASON_POINTS / UPGRADE_BUILDING: executes targeted cycles,
 *      verifies live progress delta every N actions, claims completion, and advances to the next item!
 */
class AutoQuestGemEngine {
    private var lastFullCheckAtMs: Long = 0L

    private val profileBadgeArea = NormRect(0.02f, 0.02f, 0.16f, 0.18f)
    private val seasonBadgeArea = NormRect(0.13f, 0.82f, 0.24f, 0.98f)
    // Wide non-clipping ROIs covering 16:9 through 21:9 aspect ratios (including bottom card & right progress bar!)
    private val modalContentRoi = NormRect(0.02f, 0.18f, 0.985f, 0.985f)
    private val modalTopTabsRoi = NormRect(0.02f, 0.02f, 0.96f, 0.23f)
    private val bottomObjectStripRoi = NormRect(0.14f, 0.66f, 0.86f, 0.97f)
    private val villageCenterLabelRoi = NormRect(0.22f, 0.20f, 0.78f, 0.74f)

    /**
     * Dedicated "Cày Nhiệm vụ — Hoàn thành từng mục 1" cycle invoked by [BotOrchestrator] when
     * runMode == QUEST_HUNTER. Locks onto Goal #1 in the user's queue, executes the tailored
     * strategy, verifies live progress every N actions, claims Gems, and moves cleanly to Goal #2!
     */
    suspend fun executeQuestHunterStep(
        ctx: BotExecutionContext,
        homeFarmEngine: HomeFarmEngine,
        upgradeEngine: AutoUpgradeEngine,
        builderBaseEngine: BuilderBaseFarmEngine,
    ) {
        val cfg = ctx.config.questGem
        if (!cfg.enabled) {
            BotStateStore.log("Tính năng Nhiệm vụ Gem đang tắt — bật lại trong tab Nhiệm vụ để cày!", LogLevel.WARN)
            ctx.sleep(3_000L)
            return
        }

        // Step 1: Ensure we have a scanned list of achievements/quests first
        if (BotStateStore.runtime.value.detectedQuests.isEmpty()) {
            BotStateStore.log("🎯 Chế độ Cày Nhiệm vụ: quét toàn bộ Thành tích để lập hàng đợi từng mục...", LogLevel.INFO)
            scanQuestsNow(ctx)
        }

        // Step 2: Claim any already-claimable 100% reward immediately before grinding the next one!
        val curRuntime = BotStateStore.runtime.value
        val claimable = curRuntime.detectedQuests.firstOrNull { it.claimableNow }
        if (claimable != null) {
            BotStateStore.log("🎁 Phát hiện '${claimable.title}' đã đủ điều kiện — vào bấm Nhận thưởng ngay!", LogLevel.SUCCESS)
            recheckFocusedQuest(ctx, claimable)
            return
        }

        // Step 3: Pick #1 ready target from the sequential queue (respecting pin, custom order, cooldowns)
        val nowMs = System.currentTimeMillis()
        val target = GemQuestPlanner.pickActiveTarget(
            quests = BotStateStore.runtime.value.detectedQuests,
            config = cfg,
            cooldownUntilMs = BotStateStore.runtime.value.questCooldownUntilMs,
            nowMs = nowMs,
        )
        BotStateStore.updateRuntime { it.copy(activeQuestTarget = target) }

        if (target == null) {
            val anyCooling = BotStateStore.runtime.value.detectedQuests.any {
                GemQuestPlanner.isQuestEnabledForAuto(it, cfg) &&
                    GemQuestPlanner.isQuestOnCooldown(it.id, BotStateStore.runtime.value.questCooldownUntilMs, nowMs)
            }
            if (anyCooling) {
                BotStateStore.log("⏳ Các mục tự cày hiện đang tạm chờ (cây mọc / Thợ bận) — chạy 1 trận farm Làng Chính trong lúc chờ!", LogLevel.INFO)
                homeFarmEngine.collectHomeResources(ctx)
                val snap = upgradeEngine.readFullHomeSnapshot(ctx)
                upgradeEngine.runUpgradeCycle(ctx, preSnapshot = snap)
                homeFarmEngine.runAttackCycle(ctx)
                return
            }
            BotStateStore.log("Chưa có mục tự cày nào bật trong hàng đợi — quét lại Thành tích...", LogLevel.WARN)
            scanQuestsNow(ctx)
            ctx.sleep(3_000L)
            return
        }

        val gemTag = if (target.gemReward > 0) " (+${target.gemReward} Gem)" else ""
        BotStateStore.setAction(
            "🎯 Mục #1: ${target.title} (${formatCompact(target.currentProgress)}/${formatCompact(target.targetProgress)})$gemTag",
            GameScreenState.HOME_VILLAGE,
        )

        var performedProgressAction = false

        when (target.actionType) {
            GemQuestActionType.CLEAR_OBSTACLES -> {
                val snap = upgradeEngine.readFullHomeSnapshot(ctx)
                val builders = snap?.builders ?: BuilderStatus()
                if (builders.isValid && builders.freeBuilders < 1) {
                    BotStateStore.setQuestCooldown(
                        questId = target.id,
                        durationMs = 10 * 60_000L,
                        reason = "Chưa có Thợ rảnh để dọn cây/đá",
                    )
                    BotStateStore.log(
                        "⏳ '${target.title}' cần Thợ rảnh (${builders.freeBuilders}/${builders.totalBuilders}) — tạm chuyển sang mục kế tiếp!",
                        LogLevel.INFO,
                    )
                    refreshActiveTargetInStore(cfg)
                    return
                }

                val cleared = executeObstacleClearStep(
                    ctx = ctx,
                    freeBuilders = if (builders.isValid) builders.freeBuilders else 1,
                    builderBaseEngine = builderBaseEngine,
                )
                if (cleared > 0) {
                    performedProgressAction = true
                    BotStateStore.recordQuestActionTick()
                    // Regular obstacles take 10–30s to clear -> wait briefly so builder finishes cleanly
                    BotStateStore.setAction("Chờ Thợ dọn xong $cleared chướng ngại vật (14s)...", GameScreenState.HOME_VILLAGE)
                    ctx.sleep(14_000L)
                } else {
                    BotStateStore.setQuestCooldown(
                        questId = target.id,
                        durationMs = 25 * 60_000L,
                        reason = "Hết cây/đá thường trên bản đồ (chờ mọc)",
                    )
                    BotStateStore.log(
                        "⏳ Đã quét sạch cây/đá thường cho '${target.title}' — tạm chuyển sang mục #2 và tự quay lại khi mọc thêm!",
                        LogLevel.INFO,
                    )
                    refreshActiveTargetInStore(cfg)
                    return
                }
            }

            GemQuestActionType.COLLECT_TREASURY -> {
                val collected = tryCollectClanCastleTreasury(ctx)
                if (collected) {
                    BotStateStore.recordQuestActionTick()
                    recheckFocusedQuest(ctx, target)
                    return
                }
                // No treasury loot ready right now -> win Home Village battles to unlock Star Bonus -> refills Treasury!
                BotStateStore.log(
                    "🎯 '${target.title}': đánh Làng Chính kiếm Phần thưởng Sao đổ vào Ngân khố Hội Thành!",
                    LogLevel.INFO,
                )
                homeFarmEngine.collectHomeResources(ctx)
                val snap = upgradeEngine.readFullHomeSnapshot(ctx)
                upgradeEngine.runUpgradeCycle(ctx, preSnapshot = snap)
                homeFarmEngine.runAttackCycle(ctx, questTargetOverride = target, isQuestHunterMode = true)
                tryCollectClanCastleTreasury(ctx)
                performedProgressAction = true
                BotStateStore.recordQuestActionTick()
            }

            GemQuestActionType.HOME_LOOT_DARK_ELIXIR,
            GemQuestActionType.HOME_LOOT_GOLD,
            GemQuestActionType.HOME_LOOT_ELIXIR,
            GemQuestActionType.HOME_BATTLE,
            -> {
                homeFarmEngine.collectHomeResources(ctx)
                val snap = upgradeEngine.readFullHomeSnapshot(ctx)
                val afterUp = upgradeEngine.runUpgradeCycle(ctx, preSnapshot = snap) ?: snap
                updateLiveStatsFromSnapshot(afterUp)
                homeFarmEngine.runAttackCycle(ctx, questTargetOverride = target, isQuestHunterMode = true)
                performedProgressAction = true
                BotStateStore.recordQuestActionTick()
            }

            GemQuestActionType.BUILDER_BATTLE -> {
                val rounds = GemQuestPlanner.recommendedBuilderRounds(target, cfg.recheckEveryActions)
                val fullDestruction = GemQuestPlanner.needsFullDestructionBuilderAttack(target)
                BotStateStore.log(
                    "🎯 Cày '${target.title}' (${target.currentProgress}/${target.targetProgress}): sang Căn cứ Thợ xây đánh $rounds trận" +
                        if (fullDestruction) " (đánh hết để lấy sao/phá nhà)!" else "!",
                    LogLevel.SUCCESS,
                )
                val foughtAny = builderBaseEngine.runBuilderBaseCycle(
                    ctx = ctx,
                    travelFromHome = true,
                    overrideRounds = rounds,
                    forceFullDestruction = fullDestruction,
                )
                if (foughtAny) {
                    BotStateStore.recordQuestActionTick(reset = true)
                    recheckFocusedQuest(ctx, target)
                } else {
                    BotStateStore.setQuestCooldown(
                        questId = target.id,
                        durationMs = 5 * 60_000L,
                        reason = "Tạm không sang được thuyền Căn cứ Thợ xây",
                    )
                    refreshActiveTargetInStore(cfg)
                }
                return
            }

            GemQuestActionType.SEASON_POINTS -> {
                // Execute an active actionable Season Challenge sub-quest if we scanned one; otherwise farm full battles!
                val subQuest = BotStateStore.runtime.value.detectedQuests.firstOrNull { sub ->
                    sub.source == GemQuestSource.SEASON_CHALLENGE &&
                        !sub.claimableNow &&
                        sub.isAutoActionable &&
                        !GemQuestPlanner.isQuestOnCooldown(sub.id, BotStateStore.runtime.value.questCooldownUntilMs, nowMs)
                }
                when (subQuest?.actionType) {
                    GemQuestActionType.BUILDER_BATTLE -> {
                        BotStateStore.log("🎯 '${target.title}': chạy thử thách phụ Thợ xây '${subQuest.title}'!", LogLevel.INFO)
                        builderBaseEngine.runBuilderBaseCycle(
                            ctx = ctx,
                            travelFromHome = true,
                            overrideRounds = 2,
                            forceFullDestruction = true,
                        )
                    }

                    GemQuestActionType.CLEAR_OBSTACLES -> {
                        val snap = upgradeEngine.readFullHomeSnapshot(ctx)
                        val free = snap?.builders?.freeBuilders ?: 0
                        if (free >= 1) {
                            executeObstacleClearStep(ctx, free, builderBaseEngine)
                        } else {
                            homeFarmEngine.runAttackCycle(ctx, questTargetOverride = target, isQuestHunterMode = true)
                        }
                    }

                    GemQuestActionType.COLLECT_RESOURCES -> {
                        homeFarmEngine.collectHomeResources(ctx, forceCollect = true)
                        homeFarmEngine.runAttackCycle(ctx, questTargetOverride = target, isQuestHunterMode = true)
                    }

                    else -> {
                        homeFarmEngine.collectHomeResources(ctx)
                        val snap = upgradeEngine.readFullHomeSnapshot(ctx)
                        upgradeEngine.runUpgradeCycle(ctx, preSnapshot = snap)
                        homeFarmEngine.runAttackCycle(ctx, questTargetOverride = target, isQuestHunterMode = true)
                    }
                }
                performedProgressAction = true
                BotStateStore.recordQuestActionTick()
            }

            GemQuestActionType.COLLECT_RESOURCES -> {
                homeFarmEngine.collectHomeResources(ctx, forceCollect = true)
                BotStateStore.setQuestCooldown(
                    questId = target.id,
                    durationMs = 15 * 60_000L,
                    reason = "Đã thu hoạch mỏ (chờ mỏ đầy thêm)",
                )
                BotStateStore.log("✓ Đã thu hoạch toàn bộ mỏ cho '${target.title}' — chuyển sang mục tiếp theo!", LogLevel.SUCCESS)
                refreshActiveTargetInStore(cfg)
                return
            }

            GemQuestActionType.UPGRADE_BUILDING -> {
                val snap = upgradeEngine.readFullHomeSnapshot(ctx)
                val free = snap?.builders?.freeBuilders ?: 0
                if (snap?.builders?.isValid == true && free < 1) {
                    BotStateStore.setQuestCooldown(
                        questId = target.id,
                        durationMs = 15 * 60_000L,
                        reason = "Tất cả Thợ xây đang bận nâng cấp",
                    )
                    BotStateStore.log("⏳ '${target.title}': chưa có Thợ xây rảnh — tạm chuyển sang mục kế tiếp!", LogLevel.INFO)
                    refreshActiveTargetInStore(cfg)
                    return
                }
                val beforeUpgrades = BotStateStore.runtime.value.stats.buildingsUpgraded +
                    BotStateStore.runtime.value.stats.buildingsBuilt
                upgradeEngine.runUpgradeCycle(ctx, preSnapshot = snap)
                val afterUpgrades = BotStateStore.runtime.value.stats.buildingsUpgraded +
                    BotStateStore.runtime.value.stats.buildingsBuilt
                if (afterUpgrades > beforeUpgrades) {
                    performedProgressAction = true
                    BotStateStore.recordQuestActionTick()
                } else {
                    // Not enough resources yet -> farm 1 battle to fund the upgrade!
                    BotStateStore.log("🎯 '${target.title}': farm thêm tài nguyên để nâng công trình!", LogLevel.INFO)
                    homeFarmEngine.runAttackCycle(ctx, questTargetOverride = target, isQuestHunterMode = true)
                    performedProgressAction = true
                    BotStateStore.recordQuestActionTick()
                }
            }

            GemQuestActionType.MANUAL_ONLY -> return
        }

        // Step 4: Periodic live progress verification & instant auto-claim every N actions!
        val recheckEvery = cfg.recheckEveryActions.coerceIn(1, 10)
        if (performedProgressAction && BotStateStore.runtime.value.questActionsSinceLastCheck >= recheckEvery) {
            BotStateStore.recordQuestActionTick(reset = true)
            recheckFocusedQuest(ctx, target)
        }
    }

    /**
     * Background quest/Gem pass executed inside normal Home Village farming cycles
     * (HOME_ONLY / ALTERNATE_BOTH).
     */
    suspend fun runQuestGemCycle(
        ctx: BotExecutionContext,
        builders: BuilderStatus,
    ) {
        val cfg = ctx.config.questGem
        if (!cfg.enabled) return
        val anyTaskEnabled = cfg.autoClaimAchievements ||
            cfg.autoClaimSeasonRewards ||
            cfg.autoDetectQuests ||
            cfg.autoClearGemBox ||
            cfg.autoClearObstacles
        if (!anyTaskEnabled) return

        val now = System.currentTimeMillis()
        val intervalMs = cfg.checkIntervalMinutes.coerceIn(2, 120) * 60_000L
        val hasNoQuestsYet = cfg.autoDetectQuests && BotStateStore.runtime.value.detectedQuests.isEmpty()
        val intervalDue = (lastFullCheckAtMs == 0L) || hasNoQuestsYet || (now - lastFullCheckAtMs >= intervalMs)

        // Even between intervals, detect red notification badges on Profile / Season Challenges in 0 extra OCR!
        val badgeCheck = if (!intervalDue) {
            ctx.withFrame { frame ->
                val hasProfileRed = cfg.autoClaimAchievements && ImageAnalyzer.hasRedNotificationBadge(frame, profileBadgeArea)
                val hasSeasonRed = cfg.autoClaimSeasonRewards && ImageAnalyzer.hasRedNotificationBadge(frame, seasonBadgeArea)
                hasProfileRed to hasSeasonRed
            } ?: (false to false)
        } else {
            (cfg.autoClaimAchievements || cfg.autoDetectQuests) to
                (cfg.autoClaimSeasonRewards || (cfg.autoDetectQuests && cfg.scanSeasonChallengesTab))
        }

        val shouldCheckProfile = (cfg.autoClaimAchievements || cfg.autoDetectQuests) && (intervalDue || badgeCheck.first)
        val shouldCheckSeason = (cfg.autoClaimSeasonRewards || (cfg.autoDetectQuests && cfg.scanSeasonChallengesTab)) && (intervalDue || badgeCheck.second)
        val hasFreeBuilder = builders.isValid && builders.freeBuilders >= 1
        val shouldCheckGemBox = cfg.autoClearGemBox && intervalDue && hasFreeBuilder
        val shouldCheckObstacles = cfg.autoClearObstacles && intervalDue && hasFreeBuilder

        if (!shouldCheckProfile && !shouldCheckSeason && !shouldCheckGemBox && !shouldCheckObstacles) return
        if (intervalDue) {
            lastFullCheckAtMs = now
        }

        val freshQuests = mutableListOf<GemQuestItem>()
        val scannedSources = mutableSetOf<GemQuestSource>()

        if (shouldCheckProfile) {
            val (found, sources) = scanAndClaimProfileAchievements(
                ctx = ctx,
                allowClaim = cfg.autoClaimAchievements,
                collectQuests = cfg.autoDetectQuests,
                scanBuilderTab = cfg.autoDetectQuests && cfg.scanBuilderAchievements,
            )
            freshQuests.addAll(found)
            scannedSources.addAll(sources)
        }
        if (shouldCheckSeason) {
            val foundSeason = scanAndClaimSeasonChallenges(
                ctx = ctx,
                allowClaim = cfg.autoClaimSeasonRewards,
                scanChallengesTab = cfg.autoDetectQuests && cfg.scanSeasonChallengesTab,
            )
            if (cfg.autoDetectQuests && cfg.scanSeasonChallengesTab) {
                freshQuests.addAll(foundSeason)
                scannedSources.add(GemQuestSource.SEASON_CHALLENGE)
            }
        }

        if (cfg.autoDetectQuests && scannedSources.isNotEmpty()) {
            publishScannedQuests(freshQuests, scannedSources, ctx)
        }

        // If active target is Treasury ("Thủ quỹ"), opportunistically harvest Clan Castle Treasury too!
        val curTarget = BotStateStore.runtime.value.activeQuestTarget
        if (intervalDue && curTarget?.actionType == GemQuestActionType.COLLECT_TREASURY) {
            tryCollectClanCastleTreasury(ctx)
        }

        var remainingFreeBuilders = builders.freeBuilders
        if (shouldCheckGemBox && remainingFreeBuilders >= 1) {
            if (clearGemBoxIfPresent(ctx)) {
                remainingFreeBuilders = (remainingFreeBuilders - 1).coerceAtLeast(0)
            }
        }
        if (shouldCheckObstacles && remainingFreeBuilders >= 1) {
            clearRegularObstaclesIfReady(ctx, freeBuilders = remainingFreeBuilders, allowInnerBand = false)
        }
    }

    /**
     * On-demand full Quest Radar scan triggered from the UI ("🔍 Quét toàn bộ Thành tích")
     * or automatically on entering QUEST_HUNTER mode.
     */
    suspend fun scanQuestsNow(ctx: BotExecutionContext): String {
        val cfg = ctx.config.questGem
        BotStateStore.updateRuntime { it.copy(questScanInProgress = true) }
        try {
            ensureGameReadyForProfileScan(ctx)

            val freshQuests = mutableListOf<GemQuestItem>()
            val scannedSources = mutableSetOf<GemQuestSource>()

            val (profileQuests, profileSources) = scanAndClaimProfileAchievements(
                ctx = ctx,
                allowClaim = cfg.autoClaimAchievements,
                collectQuests = true,
                scanBuilderTab = cfg.scanBuilderAchievements,
            )
            freshQuests.addAll(profileQuests)
            scannedSources.addAll(profileSources)

            if (cfg.scanSeasonChallengesTab) {
                val seasonQuests = scanAndClaimSeasonChallenges(
                    ctx = ctx,
                    allowClaim = cfg.autoClaimSeasonRewards,
                    scanChallengesTab = true,
                )
                freshQuests.addAll(seasonQuests)
                scannedSources.add(GemQuestSource.SEASON_CHALLENGE)
            }

            val merged = publishScannedQuests(freshQuests, scannedSources, ctx)
            val topTarget = GemQuestPlanner.pickActiveTarget(
                quests = merged,
                config = cfg,
                cooldownUntilMs = BotStateStore.runtime.value.questCooldownUntilMs,
            )
            return if (merged.isEmpty()) {
                "Không đọc được dòng Thành tích nào — hãy mở sẵn Làng Chính Clash of Clans rồi quét lại."
            } else {
                val actionableCount = merged.count { it.isAutoActionable }
                val totalGems = merged.sumOf { it.gemReward }
                val targetHint = topTarget?.let {
                    " | Mục #1: ${it.title} (${formatCompact(it.currentProgress)}/${formatCompact(it.targetProgress)})"
                }.orEmpty()
                "Đã quét ${merged.size} nhiệm vụ ($actionableCount tự cày • +$totalGems Gem)$targetHint"
            }
        } finally {
            BotStateStore.updateRuntime { it.copy(questScanInProgress = false) }
        }
    }

    /**
     * Waits briefly for Clash of Clans to finish loading and automatically dismisses blocking
     * Welcome-Back / Upgrade-Complete / Disconnect popups before opening Profile -> Thành tích!
     */
    private suspend fun ensureGameReadyForProfileScan(ctx: BotExecutionContext) {
        val deadline = System.currentTimeMillis() + 14_000L
        while (System.currentTimeMillis() < deadline) {
            ctx.ensureRunning()
            val check = ctx.withFrame { frame ->
                val topOcr = ctx.ocrEngine.recognizeRoi(frame, modalTopTabsRoi, enhance = true)
                if (ResourceParser.isProfileModalHeaderText(topOcr.fullText) ||
                    topOcr.lines.any { ResourceParser.isBuilderBaseProfileTabText(it.text) }
                ) {
                    return@withFrame GameScreenState.QUEST_MENU_OPEN to (null as NormPoint?)
                }
                val analysis = ctx.screenDetector.analyzeScreen(
                    frame,
                    ctx.calibration,
                    com.cocauto.helper.vision.ScreenStateDetector.COC_PACKAGE,
                )
                analysis.state to analysis.suggestedTapPoint
            } ?: break

            when (check.first) {
                GameScreenState.QUEST_MENU_OPEN,
                GameScreenState.HOME_VILLAGE,
                GameScreenState.BUILDER_BASE,
                -> return

                GameScreenState.POPUP_DIALOG -> {
                    BotStateStore.setAction("Đóng hộp thoại chào mừng trước khi quét...", GameScreenState.POPUP_DIALOG)
                    ctx.tap(check.second ?: NormPoint(0.50f, 0.83f), delayAfter = false)
                    ctx.sleep(650L)
                }

                GameScreenState.DISCONNECTED_DIALOG -> {
                    BotStateStore.setAction("Bấm Tải lại trước khi quét...", GameScreenState.DISCONNECTED_DIALOG)
                    ctx.tap(check.second ?: NormPoint(0.50f, 0.62f), delayAfter = false)
                    ctx.sleep(3_000L)
                }

                GameScreenState.LOADING -> {
                    BotStateStore.setAction("Chờ Clash of Clans tải xong...", GameScreenState.LOADING)
                    ctx.sleep(900L)
                }

                else -> {
                    ctx.sleep(500L)
                }
            }
        }
    }

    /**
     * Fast targeted recheck of the currently focused mission's source tab:
     * updates exact live progress, auto-claims any newly reached green "Nhận thưởng" button,
     * celebrates completions, and auto-unpins so the sequential queue moves cleanly to Goal #2!
     */
    suspend fun recheckFocusedQuest(
        ctx: BotExecutionContext,
        focused: GemQuestItem,
    ) {
        val cfg = ctx.config.questGem
        val prevProgress = focused.currentProgress
        BotStateStore.setAction("Kiểm tra tiến độ '${focused.title}'...", GameScreenState.QUEST_MENU_OPEN)

        val freshQuests = mutableListOf<GemQuestItem>()
        val scannedSources = mutableSetOf<GemQuestSource>()

        when (focused.source) {
            GemQuestSource.HOME_ACHIEVEMENT,
            GemQuestSource.BUILDER_ACHIEVEMENT,
            -> {
                // Unified Profile -> Làng Chính contains ALL Home + Builder Base achievements together!
                // Never skipHomeTab so Builder Base rechecks NEVER wipe Home Village quests!
                val (quests, sources) = scanAndClaimProfileAchievements(
                    ctx = ctx,
                    allowClaim = cfg.autoClaimAchievements,
                    collectQuests = true,
                    scanBuilderTab = cfg.scanBuilderAchievements || focused.source == GemQuestSource.BUILDER_ACHIEVEMENT,
                    stopEarlyTargetId = null,
                )
                freshQuests.addAll(quests)
                scannedSources.addAll(sources)
            }

            GemQuestSource.SEASON_CHALLENGE -> {
                val seasonQuests = scanAndClaimSeasonChallenges(
                    ctx = ctx,
                    allowClaim = cfg.autoClaimSeasonRewards,
                    scanChallengesTab = true,
                )
                freshQuests.addAll(seasonQuests)
                if (seasonQuests.isNotEmpty()) {
                    scannedSources.add(GemQuestSource.SEASON_CHALLENGE)
                }
            }
        }

        if (freshQuests.isEmpty() || scannedSources.isEmpty()) {
            BotStateStore.log(
                "Tạm chưa đọc được bảng Thành tích để cập nhật '${focused.title}' — giữ nguyên hàng đợi!",
                LogLevel.WARN,
            )
            return
        }

        val merged = publishScannedQuests(freshQuests, scannedSources, ctx)
        val updated = merged.firstOrNull { it.id == focused.id }

        when {
            updated == null -> {
                // Only celebrate completion if a genuine full list scan succeeded (>= 5 achievements read)!
                if (focused.source != GemQuestSource.SEASON_CHALLENGE && freshQuests.size < 5) {
                    BotStateStore.log(
                        "Quét lại '${focused.title}' chỉ thấy ${freshQuests.size} mục — bỏ qua kết luận hoàn thành để tránh nhận nhầm!",
                        LogLevel.WARN,
                    )
                    return
                }
                BotStateStore.recordQuestCompletedInSession(focused.title, focused.gemReward)
                BotStateStore.log(
                    "🏆 HOÀN THÀNH '${focused.title}'${if (focused.gemReward > 0) " (+${focused.gemReward} Gem)" else ""}! Chuyển sang mục tiếp theo!",
                    LogLevel.SUCCESS,
                )
                clearPinnedIfMatches(ctx, focused.id)
            }

            updated.targetProgress > focused.targetProgress -> {
                // Advanced to next star tier (e.g. 1★ -> 2★ or 2★ -> 3★)!
                BotStateStore.recordQuestCompletedInSession("${focused.title} (lên sao)", focused.gemReward)
                BotStateStore.log(
                    "⭐ Đạt mốc sao '${focused.title}' (+${focused.gemReward} Gem)! Mốc mới: ${formatCompact(updated.currentProgress)}/${formatCompact(updated.targetProgress)}",
                    LogLevel.SUCCESS,
                )
            }

            updated.currentProgress > prevProgress -> {
                val delta = updated.currentProgress - prevProgress
                BotStateStore.log(
                    "📈 '${updated.title}': ${formatCompact(prevProgress)} → ${formatCompact(updated.currentProgress)}/${formatCompact(updated.targetProgress)} (+${formatCompact(delta)} • ${updated.progressPercent}%)",
                    LogLevel.SUCCESS,
                )
            }

            else -> {
                BotStateStore.log(
                    "🔍 Tiến độ '${updated.title}': ${formatCompact(updated.currentProgress)}/${formatCompact(updated.targetProgress)} (${updated.progressPercent}%)",
                    LogLevel.INFO,
                )
            }
        }
    }

    private fun clearPinnedIfMatches(ctx: BotExecutionContext, completedId: String) {
        val curCfg = BotStateStore.config.value
        if (curCfg.questGem.pinnedQuestId == completedId) {
            val nextCfg = curCfg.copy(questGem = curCfg.questGem.copy(pinnedQuestId = ""))
            BotStateStore.updateConfig(nextCfg)
            ConfigStorage(ctx.appContext).saveConfig(nextCfg)
            refreshActiveTargetInStore(nextCfg.questGem)
        }
    }

    private fun refreshActiveTargetInStore(cfg: com.cocauto.helper.model.QuestGemConfig) {
        val snap = BotStateStore.runtime.value
        val ranked = GemQuestPlanner.rankQuests(snap.detectedQuests, cfg, snap.questCooldownUntilMs)
        val top = GemQuestPlanner.pickActiveTarget(ranked, cfg, snap.questCooldownUntilMs)
        BotStateStore.updateRuntime { it.copy(detectedQuests = ranked, activeQuestTarget = top) }
    }

    private fun publishScannedQuests(
        freshQuests: List<GemQuestItem>,
        scannedSources: Set<GemQuestSource>,
        ctx: BotExecutionContext,
    ): List<GemQuestItem> {
        val cfg = ctx.config.questGem
        val snap = BotStateStore.runtime.value
        val merged = GemQuestParser.mergeDetectedQuests(snap.detectedQuests, freshQuests, scannedSources)
        val ranked = GemQuestPlanner.rankQuests(merged, cfg, snap.questCooldownUntilMs)
        val topTarget = GemQuestPlanner.pickActiveTarget(ranked, cfg, snap.questCooldownUntilMs)
        BotStateStore.updateDetectedQuests(ranked, topTarget)

        if (ranked.isNotEmpty()) {
            val topStr = topTarget?.let {
                " | Mục #1: ${it.title} (${formatCompact(it.currentProgress)}/${formatCompact(it.targetProgress)} • ${it.progressPercent}% • +${it.gemReward} Gem)"
            }.orEmpty()
            BotStateStore.log(
                "Radar Nhiệm vụ: ${ranked.size} mục (${ranked.count { it.isAutoActionable }} tự cày)$topStr",
                LogLevel.SUCCESS,
            )
        }
        return ranked
    }

    /**
     * Opens Player Profile (top-left XP badge), verifies modal opened, scans & scrolls COMPLETELY
     * through Home Village Thành tích (up to 20 pages) and/or Builder Base Thành tích (up to 10 pages),
     * claims every verified FREE green button, and extracts all uncompleted Gem achievements.
     */
    private suspend fun scanAndClaimProfileAchievements(
        ctx: BotExecutionContext,
        allowClaim: Boolean,
        collectQuests: Boolean,
        scanBuilderTab: Boolean,
        stopEarlyTargetId: String? = null,
    ): Pair<List<GemQuestItem>, Set<GemQuestSource>> {
        val cal = ctx.calibration
        BotStateStore.setAction("Mở Hồ sơ quét toàn bộ Thành tích...", GameScreenState.QUEST_MENU_OPEN)

        // Check if Profile modal is ALREADY open (e.g. user opened Hồ sơ manually before tapping Scan!)
        var modalOpen = isProfileModalCurrentlyOpen(ctx)
        val wasAlreadyOpen = modalOpen

        if (!modalOpen) {
            // Never try to tap Profile while in an active battle / loading screen!
            val screenCheck = ctx.withFrame { frame ->
                ctx.screenDetector.analyzeScreen(
                    frame,
                    cal,
                    com.cocauto.helper.vision.ScreenStateDetector.COC_PACKAGE,
                ).state
            }
            if (screenCheck == GameScreenState.BATTLE_ACTIVE ||
                screenCheck == GameScreenState.BATTLE_SCOUT ||
                screenCheck == GameScreenState.SEARCHING_CLOUDS
            ) {
                BotStateStore.log("Đang trong trận đánh — hoãn mở Hồ sơ để giữ nguyên danh sách nhiệm vụ!", LogLevel.WARN)
                return emptyList<GemQuestItem>() to emptySet()
            }

            for (attempt in 1..2) {
                ctx.ensureRunning()
                ctx.tap(cal.profileBadgeButton, delayAfter = false)
                ctx.sleep(850L)
                modalOpen = isProfileModalCurrentlyOpen(ctx)
                if (modalOpen) break
                closeModalSafely(ctx)
                ctx.sleep(300L)
            }
        }

        if (!modalOpen) {
            BotStateStore.log("Không mở được bảng Hồ sơ Thành tích — hủy quét an toàn (giữ nguyên danh sách cũ)!", LogLevel.WARN)
            return emptyList<GemQuestItem>() to emptySet()
        }

        val collected = mutableListOf<GemQuestItem>()
        val scannedSources = mutableSetOf<GemQuestSource>()
        var totalClaimed = 0
        var totalGems = 0

        // Unified single-pass scan of "Hồ sơ của tôi -> Làng Chính -> Thành tích"
        // Always tap "Làng Chính" sub-tab if visible (even when opened from Builder Base!) so ALL
        // Home Village + Builder Base + Clan Capital achievements are read in one complete pass!
        val homeTabPt = ctx.withFrame { frame ->
            val tabOcr = ctx.ocrEngine.recognizeRoi(frame, modalTopTabsRoi, enhance = true)
            tabOcr.lines.firstOrNull { ResourceParser.isHomeProfileTabText(it.text) }?.center
        }
        if (homeTabPt != null) {
            ctx.tap(homeTabPt, delayAfter = false)
            ctx.sleep(480L)
        }
        val (profileQuests, profileClaimed, profileGems) = scanCurrentAchievementList(
            ctx = ctx,
            source = GemQuestSource.HOME_ACHIEVEMENT,
            allowClaim = allowClaim,
            collectQuests = collectQuests,
            maxPages = 24,
            skipInitialHeaderSwipe = wasAlreadyOpen,
            stopEarlyTargetId = stopEarlyTargetId,
        )
        // Filter Builder Base achievements out only if the user explicitly disabled scanBuilderTab
        val filteredProfileQuests = if (scanBuilderTab) {
            profileQuests
        } else {
            profileQuests.filter { it.source != GemQuestSource.BUILDER_ACHIEVEMENT }
        }
        collected.addAll(filteredProfileQuests)
        // Only mark a source as freshly scanned if we ACTUALLY read rows for it (prevents accidental wipe!)
        if (filteredProfileQuests.any { it.source == GemQuestSource.HOME_ACHIEVEMENT }) {
            scannedSources.add(GemQuestSource.HOME_ACHIEVEMENT)
        }
        if (scanBuilderTab && filteredProfileQuests.any { it.source == GemQuestSource.BUILDER_ACHIEVEMENT }) {
            scannedSources.add(GemQuestSource.BUILDER_ACHIEVEMENT)
        }
        totalClaimed += profileClaimed
        totalGems += profileGems

        if (totalClaimed > 0) {
            val suffix = if (totalGems > 0) " (~+$totalGems Gem)" else ""
            BotStateStore.log("🎉 Đã bấm nhận $totalClaimed mốc Thành tích$suffix!", LogLevel.SUCCESS)
        } else if (!collectQuests) {
            BotStateStore.log("Đã quét Thành tích — chưa có mốc Gem mới cần nhận.", LogLevel.INFO)
        }
        closeModalSafely(ctx)
        return collected to scannedSources
    }

    private suspend fun isProfileModalCurrentlyOpen(ctx: BotExecutionContext): Boolean {
        return ctx.withFrame { frame ->
            val topOcr = ctx.ocrEngine.recognizeRoi(frame, modalTopTabsRoi, enhance = true)
            ResourceParser.isProfileModalHeaderText(topOcr.fullText) ||
                topOcr.lines.any {
                    ResourceParser.isHomeProfileTabText(it.text) ||
                        ResourceParser.isBuilderBaseProfileTabText(it.text)
                }
        } ?: false
    }

    private suspend fun scanCurrentAchievementList(
        ctx: BotExecutionContext,
        source: GemQuestSource,
        allowClaim: Boolean,
        collectQuests: Boolean,
        maxPages: Int,
        skipInitialHeaderSwipe: Boolean = false,
        stopEarlyTargetId: String? = null,
    ): Triple<List<GemQuestItem>, Int, Int> {
        val found = mutableListOf<GemQuestItem>()
        var claimed = 0
        var gems = 0
        var lastSignature = ""
        var consecutiveSameSig = 0

        // Swipe past the top player header cleanly (single gentle swipe so the very top achievements
        // like Anh hùng Trộm cướp & Thủ quỹ are NEVER skipped; Hero badges 1/40 are filtered by parser!)
        if (!skipInitialHeaderSwipe) {
            ctx.swipe(
                from = NormPoint(0.50f, 0.82f),
                to = NormPoint(0.50f, 0.24f),
                durationMs = 340L,
            )
            ctx.sleep(420L)
        }

        for (page in 0 until maxPages) {
            ctx.ensureRunning()
            BotStateStore.setAction(
                "Quét ${source.label} (trang ${page + 1}) — đã thấy ${found.size} mục...",
                GameScreenState.QUEST_MENU_OPEN,
            )

            val scanResult = ctx.withFrame { frame ->
                val ocr = ctx.ocrEngine.recognizeRoi(frame, modalContentRoi, enhance = true)
                val sig = ocr.lines
                    .sortedBy { it.bounds.centerY }
                    .take(10)
                    .joinToString("|") { it.text.trim() }
                val buttons = if (allowClaim) {
                    ResourceParser.findSafeClaimButtons(ocr.lines) { line ->
                        ImageAnalyzer.isGreenActionButton(frame, line.bounds)
                    }
                } else {
                    emptyList()
                }
                val parsedQuests = if (collectQuests) {
                    val primary = GemQuestParser.parseQuestsFromOcrLines(ocr.lines, source)
                    // If any row had Gem=0 (e.g. ML Kit merged description + XP/Gem), run a sharp isolated
                    // crop of ONLY the Reward column (x 0.48..0.78) and keep ONLY numeric reward tokens
                    // (never clipped description text fragments!) to recover exact Gem rewards cleanly!
                    if (primary.any { it.gemReward == 0 } && source != GemQuestSource.SEASON_CHALLENGE) {
                        val rewardOcr = ctx.ocrEngine.recognizeRoi(
                            frame,
                            NormRect(0.48f, 0.18f, 0.78f, 0.985f),
                            enhance = true,
                        )
                        val cleanRewardLines = rewardOcr.lines.filter { line ->
                            !line.text.contains("/") &&
                                !line.text.contains("%") &&
                                line.text.count { ch -> ch.isLetter() } <= 2 &&
                                line.text.any { ch -> ch.isDigit() }
                        }
                        val combinedLines = ocr.lines + cleanRewardLines
                        GemQuestParser.parseQuestsFromOcrLines(combinedLines, source)
                    } else {
                        primary
                    }
                } else {
                    emptyList()
                }
                Triple(sig, buttons, parsedQuests)
            } ?: break

            val (sig, claimButtons, parsedQuests) = scanResult
            if (parsedQuests.isNotEmpty()) {
                for (q in parsedQuests) {
                    val idx = found.indexOfFirst { it.id == q.id }
                    if (idx < 0) {
                        found.add(q)
                    } else {
                        found[idx] = GemQuestParser.mergeBestReading(found[idx], q)
                    }
                }
            }

            if (claimButtons.isNotEmpty()) {
                for (btn in claimButtons) {
                    ctx.ensureRunning()
                    ctx.tap(btn.tapPoint, delayAfter = false)
                    ctx.sleep(520L)
                    claimed++
                    gems += btn.estimatedGems
                    val gemTag = if (btn.estimatedGems > 0) " (+${btn.estimatedGems} Gem)" else ""
                    BotStateStore.log("🎁 Đã bấm Nhận thưởng Thành tích$gemTag!", LogLevel.SUCCESS)
                    BotStateStore.recordQuestCompletedInSession("Thành tích", btn.estimatedGems)
                }
                BotStateStore.updateStats { s ->
                    s.copy(
                        questsClaimed = s.questsClaimed + claimButtons.size,
                        gemsEarned = s.gemsEarned + claimButtons.sumOf { it.estimatedGems },
                    )
                }
                // After claiming, don't count same signature so next scroll still reads cleanly
                consecutiveSameSig = 0
            }

            if (stopEarlyTargetId != null && found.any { it.id == stopEarlyTargetId } && claimButtons.isEmpty()) {
                break
            }

            if (page > 0 && sig.isNotBlank() && sig == lastSignature) {
                consecutiveSameSig++
                if (consecutiveSameSig >= 2) break
            } else {
                consecutiveSameSig = 0
            }
            lastSignature = sig

            if (page + 1 < maxPages) {
                // Smooth ~48% viewport swipe guarantees overlapping coverage with ZERO skipped rows!
                ctx.swipe(
                    from = NormPoint(0.50f, 0.82f),
                    to = NormPoint(0.50f, 0.34f),
                    durationMs = 380L,
                )
                ctx.sleep(420L)
            }
        }
        return Triple(found, claimed, gems)
    }

    /**
     * Opens Season / Starter Challenges (blue shield badge beside Attack):
     * 1. Optionally scans the "Thử thách" / "Challenges" tab to detect daily & active tasks.
     * 2. Switches to "Phần thưởng" / "Rewards" tab and claims every verified FREE green "Nhận" button.
     */
    private suspend fun scanAndClaimSeasonChallenges(
        ctx: BotExecutionContext,
        allowClaim: Boolean,
        scanChallengesTab: Boolean,
    ): List<GemQuestItem> {
        val cal = ctx.calibration
        val cfg = ctx.config.questGem
        BotStateStore.setAction("Kiểm tra Thử thách Mùa nhận thưởng...", GameScreenState.QUEST_MENU_OPEN)
        ctx.tap(cal.seasonChallengesButton, delayAfter = false)
        ctx.sleep(780L)

        val seasonQuests = mutableListOf<GemQuestItem>()

        // 1. Optional scan of active "Thử thách" / "Challenges" tab
        if (scanChallengesTab) {
            val challengesTabPt = ctx.withFrame { frame ->
                val tabOcr = ctx.ocrEngine.recognizeRoi(frame, modalTopTabsRoi, enhance = true)
                tabOcr.lines.firstOrNull { ResourceParser.isChallengesTabText(it.text) }?.center
            }
            if (challengesTabPt != null) {
                ctx.tap(challengesTabPt, delayAfter = false)
                ctx.sleep(540L)
                var lastSig = ""
                for (page in 0..3) {
                    ctx.ensureRunning()
                    val pair = ctx.withFrame { frame ->
                        val ocr = ctx.ocrEngine.recognizeRoi(frame, modalContentRoi, enhance = true)
                        val sig = ocr.lines.take(6).joinToString("|") { it.text.trim() }
                        sig to GemQuestParser.parseQuestsFromOcrLines(ocr.lines, GemQuestSource.SEASON_CHALLENGE)
                    } ?: break
                    for (q in pair.second) {
                        if (seasonQuests.none { it.id == q.id }) seasonQuests.add(q)
                    }
                    if (page > 0 && pair.first.isNotBlank() && pair.first == lastSig) break
                    lastSig = pair.first
                    if (page < 3) {
                        ctx.swipe(
                            from = NormPoint(0.50f, 0.80f),
                            to = NormPoint(0.50f, 0.34f),
                            durationMs = 340L,
                        )
                        ctx.sleep(400L)
                    }
                }
            }
        }

        // 2. Switch to "Phần thưởng" / "Rewards" tab and claim FREE rewards
        if (allowClaim) {
            val rewardsTabPoint = ctx.withFrame { frame ->
                val tabOcr = ctx.ocrEngine.recognizeRoi(frame, modalTopTabsRoi, enhance = true)
                tabOcr.lines.firstOrNull { ResourceParser.isRewardsTabText(it.text) }?.center
            }
            if (rewardsTabPoint != null) {
                ctx.tap(rewardsTabPoint, delayAfter = false)
                ctx.sleep(540L)
            }

            var totalClaimed = 0
            var totalGems = 0

            for (page in 0..2) {
                ctx.ensureRunning()
                val claimButtons = ctx.withFrame { frame ->
                    val ocr = ctx.ocrEngine.recognizeRoi(frame, modalContentRoi, enhance = true)
                    ResourceParser.findSafeClaimButtons(ocr.lines) { line ->
                        ImageAnalyzer.isGreenActionButton(frame, line.bounds)
                    }
                }.orEmpty()

                if (claimButtons.isNotEmpty()) {
                    for (btn in claimButtons) {
                        ctx.ensureRunning()
                        ctx.tap(btn.tapPoint, delayAfter = false)
                        ctx.sleep(520L)

                        var bonusGems = btn.estimatedGems
                        val overflowGems = handleOverflowToGemsPopup(ctx, allowConvert = cfg.autoConvertFullRewardsToGems)
                        if (overflowGems > 0) bonusGems += overflowGems

                        totalClaimed++
                        totalGems += bonusGems
                        val gemTag = if (bonusGems > 0) " (+$bonusGems Gem)" else ""
                        BotStateStore.log("Đã nhận thưởng Thử thách Mùa$gemTag!", LogLevel.SUCCESS)
                        BotStateStore.updateStats { s ->
                            s.copy(
                                questsClaimed = s.questsClaimed + 1,
                                gemsEarned = s.gemsEarned + bonusGems,
                            )
                        }
                    }
                }

                if (page < 2) {
                    ctx.swipe(
                        from = NormPoint(0.80f, 0.68f),
                        to = NormPoint(0.24f, 0.68f),
                        durationMs = 360L,
                    )
                    ctx.sleep(420L)
                }
            }

            if (totalClaimed > 0) {
                val suffix = if (totalGems > 0) " (+$totalGems Gem)" else ""
                BotStateStore.log("Đã nhận $totalClaimed phần thưởng Thử thách Mùa$suffix!", LogLevel.SUCCESS)
            }
        }

        closeModalSafely(ctx)
        return seasonQuests
    }

    /**
     * Locates the Clan Castle ("Hội Thành") in Home Village, opens "Ngân khố" ("Treasury"),
     * and taps the verified green "Thu thập" ("Collect") button if loot is available — directly
     * advancing the "Thủ quỹ / Treasurer" (+100 / +1000 Gem) achievement!
     */
    suspend fun tryCollectClanCastleTreasury(ctx: BotExecutionContext): Boolean {
        val cal = ctx.calibration
        BotStateStore.setAction("Kiểm tra & thu Ngân khố Hội Thành (Thủ quỹ)...", GameScreenState.HOME_VILLAGE)
        ctx.zoomOutCamera()
        ctx.sleep(240L)

        // Build ordered candidate tap points: calibrated Clan Castle point + any floating Clan Name label in base center
        val candidatePoints = mutableListOf(cal.clanCastlePoint)
        val bannerPoint = ctx.withFrame { frame ->
            val ocr = ctx.ocrEngine.recognizeRoi(frame, villageCenterLabelRoi, enhance = true)
            // Floating clan name banner sits directly above the Clan Castle roof
            ocr.lines
                .filter { line ->
                    val norm = ResourceParser.normalizeForMatch(line.text)
                    line.text.count { it.isLetter() } >= 3 &&
                        !norm.contains("ngu") &&
                        !norm.contains("day") &&
                        !norm.contains("full") &&
                        !norm.contains("sleep") &&
                        !norm.contains("cap ") &&
                        !norm.contains("lv")
                }
                .minByOrNull { kotlin.math.hypot(it.center.x - 0.50, it.center.y - 0.46) }
                ?.let { NormPoint(it.center.x, (it.center.y + 0.045f).coerceIn(0.18f, 0.78f)) }
        }
        if (bannerPoint != null) {
            candidatePoints.add(0, bannerPoint)
        }

        for (pt in candidatePoints.take(2)) {
            ctx.ensureRunning()
            ctx.tap(pt, delayAfter = false)
            ctx.sleep(580L)

            val treasuryBtn = ctx.withFrame { frame ->
                val ocr = ctx.ocrEngine.recognizeRoi(frame, bottomObjectStripRoi, enhance = true)
                val looksLikeCc = ResourceParser.isClanCastleLabelText(ocr.fullText) ||
                    ocr.lines.any { ResourceParser.isTreasuryButtonText(it.text) }
                if (!looksLikeCc) return@withFrame null
                ocr.lines.firstOrNull { ResourceParser.isTreasuryButtonText(it.text) }?.center
            }

            if (treasuryBtn != null) {
                ctx.tap(treasuryBtn, delayAfter = false)
                ctx.sleep(680L)

                val collectBtn = ctx.withFrame { frame ->
                    val dialogOcr = ctx.ocrEngine.recognizeRoi(frame, cal.dialogCenterRoi, enhance = true)
                    dialogOcr.lines.firstOrNull { line ->
                        ResourceParser.isCollectTreasuryButtonText(line.text) &&
                            ImageAnalyzer.isGreenActionButton(frame, line.bounds)
                    }?.center
                }

                if (collectBtn != null) {
                    ctx.tap(collectBtn, delayAfter = false)
                    ctx.sleep(580L)
                    // Confirm if a second confirmation prompt appears ("Kho đã đầy một phần...")
                    val confirmBtn = ctx.withFrame { frame ->
                        val dlg = ctx.ocrEngine.recognizeRoi(frame, cal.dialogCenterRoi, enhance = true)
                        dlg.lines.firstOrNull { line ->
                            ResourceParser.isConfirmDialogButtonText(line.text) &&
                                ImageAnalyzer.isGreenActionButton(frame, line.bounds)
                        }?.center
                    }
                    if (confirmBtn != null) {
                        ctx.tap(confirmBtn, delayAfter = false)
                        ctx.sleep(480L)
                    }
                    closeModalSafely(ctx)
                    BotStateStore.log("💰 Đã thu thập Vàng/Tiên dược từ Ngân khố Hội Thành (cày Thủ quỹ)!", LogLevel.SUCCESS)
                    return true
                }

                closeModalSafely(ctx)
                return false
            }

            ctx.tap(cal.dismissAreaPoint, delayAfter = false)
            ctx.sleep(240L)
        }
        return false
    }

    /**
     * Dedicated obstacle clearing step for "Gọn gàng và Sạch sẽ" (+Gem Box + regular trees/bushes/rocks).
     * Clears Home Village first; if 0 found and enabled, also clears Builder Base regular obstacles!
     */
    private suspend fun executeObstacleClearStep(
        ctx: BotExecutionContext,
        freeBuilders: Int,
        builderBaseEngine: BuilderBaseFarmEngine,
    ): Int {
        val cfg = ctx.config.questGem
        var totalCleared = 0
        var remaining = freeBuilders.coerceAtLeast(1)

        if (cfg.autoClearGemBox && remaining >= 1) {
            if (clearGemBoxIfPresent(ctx)) {
                totalCleared++
                remaining = (remaining - 1).coerceAtLeast(0)
            }
        }
        if (remaining >= 1) {
            val homeCleared = clearRegularObstaclesIfReady(ctx, freeBuilders = remaining, allowInnerBand = false)
            totalCleared += homeCleared
        }

        // Builder Base obstacles ALSO count toward "Gọn gàng và Sạch sẽ / Nice and Tidy"!
        if (totalCleared == 0 && cfg.autoClearBuilderBaseObstacles && cfg.autoSwitchVillageForQuests) {
            BotStateStore.log("🌳 Hết cây thường ở Làng Chính — sang Căn cứ Thợ xây kiểm tra cây/đá!", LogLevel.INFO)
            builderBaseEngine.switchToBuilderBase(ctx)
            val bbCleared = clearRegularObstaclesIfReady(ctx, freeBuilders = 1, allowInnerBand = true)
            totalCleared += bbCleared
            builderBaseEngine.switchBackToHomeVillage(ctx)
        }
        return totalCleared
    }

    private suspend fun handleOverflowToGemsPopup(
        ctx: BotExecutionContext,
        allowConvert: Boolean,
    ): Int {
        val result = ctx.withFrame { frame ->
            val dialogOcr = ctx.ocrEngine.recognizeRoi(frame, ctx.calibration.dialogCenterRoi, enhance = true)
            val full = dialogOcr.fullText
            if (!ResourceParser.isConvertOverflowToGemsDialog(full)) {
                return@withFrame null
            }
            val gems = dialogOcr.lines
                .mapNotNull { ResourceParser.parseResourceNumber(it.text) }
                .firstOrNull { it in 5L..100L }
                ?.toInt() ?: 10
            val confirmBtn = dialogOcr.lines
                .filter { it.bounds.centerY > 0.50f }
                .firstOrNull { line ->
                    val n = ResourceParser.normalizeForMatch(line.text)
                    (ResourceParser.isConfirmDialogButtonText(line.text) || n.contains("ban") || n.contains("sell")) &&
                        ImageAnalyzer.isGreenActionButton(frame, line.bounds)
                }?.center
            val cancelBtn = dialogOcr.lines
                .filter { it.bounds.centerY > 0.50f }
                .firstOrNull { line ->
                    val n = ResourceParser.normalizeForMatch(line.text)
                    n == "huy" || n == "cancel" || n == "khong" || n == "no"
                }?.center
            Triple(gems, confirmBtn, cancelBtn)
        } ?: return 0

        val (gems, confirmBtn, cancelBtn) = result
        return if (allowConvert && confirmBtn != null) {
            ctx.tap(confirmBtn, delayAfter = false)
            ctx.sleep(480L)
            gems
        } else {
            ctx.tap(cancelBtn ?: ctx.calibration.dismissAreaPoint, delayAfter = false)
            ctx.sleep(400L)
            0
        }
    }

    /**
     * Scans zoomed-out Home Village grass for a Gem Box ("Hộp Ngọc", +25 free Gems).
     * Strictly verifies OCR says "Hộp Ngọc" / "Gem Box" before tapping "Loại bỏ" / "Remove"!
     */
    private suspend fun clearGemBoxIfPresent(ctx: BotExecutionContext): Boolean {
        val cal = ctx.calibration
        val candidates = ctx.withFrame { frame ->
            ImageAnalyzer.findGemBoxPoints(frame, maxPoints = 4)
        }.orEmpty()
        if (candidates.isEmpty()) return false

        for (pt in candidates) {
            ctx.ensureRunning()
            ctx.tap(pt, delayAfter = false)
            ctx.sleep(580L)

            val removeTap = ctx.withFrame { frame ->
                val ocr = ctx.ocrEngine.recognizeRoi(frame, bottomObjectStripRoi, enhance = true)
                if (!ResourceParser.isGemBoxLabelText(ocr.fullText)) {
                    return@withFrame null
                }
                val removeLine = ocr.lines.firstOrNull { ResourceParser.isRemoveObstacleButtonText(it.text) }
                    ?: return@withFrame null
                val costLine = ocr.lines.firstOrNull { line ->
                    val n = ResourceParser.parseResourceNumber(line.text)
                    n != null && n >= 100L && line.text.count { it.isLetter() } <= 2
                }
                if (costLine != null) {
                    val cur = ImageAnalyzer.detectCurrencyForCost(frame, costLine.bounds)
                    val isRed = ImageAnalyzer.isCostTextRedUnaffordable(frame, costLine.bounds)
                    if (cur == CurrencyType.GEMS || isRed) {
                        return@withFrame null
                    }
                }
                removeLine.center
            }

            if (removeTap != null) {
                BotStateStore.setAction("Đang dọn Hộp Ngọc (+25 Gem)!", GameScreenState.HOME_VILLAGE)
                ctx.tap(removeTap, delayAfter = false)
                ctx.sleep(650L)
                ctx.tap(cal.dismissAreaPoint, delayAfter = false)
                ctx.sleep(300L)

                BotStateStore.updateStats { s ->
                    s.copy(
                        questsClaimed = s.questsClaimed + 1,
                        gemsEarned = s.gemsEarned + 25,
                        obstaclesCleared = s.obstaclesCleared + 1,
                    )
                }
                BotStateStore.log("Đã cho Thợ dọn Hộp Ngọc (+25 Gem miễn phí)!", LogLevel.SUCCESS)
                return true
            } else {
                ctx.tap(cal.dismissAreaPoint, delayAfter = false)
                ctx.sleep(250L)
            }
        }
        return false
    }

    /**
     * Safely clears respawnable regular trees, bushes, fallen trunks, mushrooms, and small stones
     * around the zoomed-out village to progress "Gọn gàng và Sạch sẽ / Nice and Tidy" & farm 0..6 Gems!
     * Strictly protects special/event/seasonal obstacles and NEVER spends Gems or red costs.
     */
    private suspend fun clearRegularObstaclesIfReady(
        ctx: BotExecutionContext,
        freeBuilders: Int,
        allowInnerBand: Boolean = false,
    ): Int {
        val cfg = ctx.config.questGem
        val cal = ctx.calibration
        val maxToClear = minOf(cfg.maxObstaclesPerCycle.coerceIn(1, 5), freeBuilders.coerceAtLeast(0))
        if (maxToClear <= 0) return 0

        val maxCost = cfg.maxObstacleClearCost.coerceIn(250L, 100_000L)
        ctx.zoomOutCamera()
        ctx.sleep(240L)

        val candidates = ctx.withFrame { frame ->
            ImageAnalyzer.findClearableObstaclePoints(frame, maxPoints = 10, allowInnerBand = allowInnerBand)
        }.orEmpty()
        if (candidates.isEmpty()) return 0

        var clearedCount = 0
        for (pt in candidates) {
            if (clearedCount >= maxToClear) break
            ctx.ensureRunning()
            ctx.tap(pt, delayAfter = false)
            ctx.sleep(560L)

            val verified = ctx.withFrame { frame ->
                val ocr = ctx.ocrEngine.recognizeRoi(frame, bottomObjectStripRoi, enhance = true)
                val full = ocr.fullText
                if (ResourceParser.isSpecialProtectedObstacleText(full)) {
                    return@withFrame null
                }
                if (!ResourceParser.isRegularClearableObstacleText(full)) {
                    return@withFrame null
                }
                val removeLine = ocr.lines.firstOrNull { ResourceParser.isRemoveObstacleButtonText(it.text) }
                    ?: return@withFrame null
                val costLine = ocr.lines.firstOrNull { line ->
                    val n = ResourceParser.parseResourceNumber(line.text)
                    n != null && n >= 50L && line.text.count { it.isLetter() } <= 2
                }
                val costVal = costLine?.let { ResourceParser.parseResourceNumber(it.text) } ?: 0L
                if (costLine != null) {
                    val cur = ImageAnalyzer.detectCurrencyForCost(frame, costLine.bounds)
                    val isRed = ImageAnalyzer.isCostTextRedUnaffordable(frame, costLine.bounds)
                    if (cur == CurrencyType.GEMS || isRed || costVal > maxCost) {
                        return@withFrame null
                    }
                }
                val nameLine = ocr.lines
                    .filter { it.bounds.centerY < removeLine.bounds.top }
                    .firstOrNull { it.text.count { ch -> ch.isLetter() } >= 3 }
                    ?.text?.trim() ?: "Chướng ngại vật"
                Triple(nameLine, costVal, removeLine.center)
            }

            if (verified != null) {
                val (obsName, obsCost, removePt) = verified
                BotStateStore.setAction("Dọn '$obsName' kiếm Gem & Gọn gàng và Sạch sẽ...", GameScreenState.HOME_VILLAGE)
                ctx.tap(removePt, delayAfter = false)
                ctx.sleep(650L)
                ctx.tap(cal.dismissAreaPoint, delayAfter = false)
                ctx.sleep(300L)

                clearedCount++
                BotStateStore.updateStats { s ->
                    s.copy(obstaclesCleared = s.obstaclesCleared + 1)
                }
                val costTag = if (obsCost > 0L) " ($obsCost)" else ""
                BotStateStore.log("🌳 Đã cho Thợ dọn '$obsName'$costTag — cày Gọn gàng và Sạch sẽ & kiếm Gem!", LogLevel.SUCCESS)
            } else {
                ctx.tap(cal.dismissAreaPoint, delayAfter = false)
                ctx.sleep(240L)
            }
        }
        return clearedCount
    }

    private fun updateLiveStatsFromSnapshot(snap: HomeStatusSnapshot?) {
        if (snap == null) return
        val res = snap.resources
        val fill = snap.storageFill
        val bld = snap.builders
        BotStateStore.updateStats {
            it.copy(
                lastHomeResources = if (res.gold > 0L || res.elixir > 0L) res else it.lastHomeResources,
                lastStorageFill = if (fill.goldPercent > 0 || fill.elixirPercent > 0) fill else it.lastStorageFill,
                lastBuilderStatus = if (bld.isValid) bld else it.lastBuilderStatus,
            )
        }
    }

    private suspend fun closeModalSafely(ctx: BotExecutionContext) {
        val cal = ctx.calibration
        val redX = ctx.withFrame { frame -> ImageAnalyzer.findRedCloseButton(frame) }
        ctx.tap(redX ?: cal.modalCloseButton, delayAfter = false)
        ctx.sleep(420L)
        ctx.tap(cal.dismissAreaPoint, delayAfter = false)
        ctx.sleep(280L)
    }

    companion object {
        fun formatCompact(value: Long): String = when {
            value >= 1_000_000_000L -> String.format("%.2fB", value / 1_000_000_000.0)
            value >= 1_000_000L -> String.format("%.2fM", value / 1_000_000.0)
            value >= 10_000L -> String.format("%.1fK", value / 1_000.0)
            else -> value.toString()
        }
    }
}
