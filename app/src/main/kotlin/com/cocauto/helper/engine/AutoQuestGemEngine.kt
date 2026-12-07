package com.cocauto.helper.engine

import com.cocauto.helper.model.BotStateStore
import com.cocauto.helper.model.BuilderStatus
import com.cocauto.helper.model.CurrencyType
import com.cocauto.helper.model.GameScreenState
import com.cocauto.helper.model.GemQuestItem
import com.cocauto.helper.model.GemQuestSource
import com.cocauto.helper.model.LogLevel
import com.cocauto.helper.model.NormPoint
import com.cocauto.helper.model.NormRect
import com.cocauto.helper.vision.GemQuestParser
import com.cocauto.helper.vision.ImageAnalyzer
import com.cocauto.helper.vision.ResourceParser

/**
 * Smart FREE Gem & Quest Automation Engine:
 * 1. Gem Quest Radar: scans Profile -> Thành tích (Home Village + Builder Base) AND Season Challenges
 *    via ML Kit OCR to extract uncompleted quests (title, progress e.g. 73/75, +Gem reward, category),
 *    ranks them by the user's chosen priority (default: Closest-to-Completion %), and publishes the
 *    live list + #1 target to [BotStateStore] for UI customization & cross-village execution.
 * 2. Instant Reward Claiming: taps every verified FREE green "Nhận thưởng" / "Claim" button
 *    (strictly rejecting Gold Pass / paid offers) and optionally converts overflow items to Gems.
 * 3. Safe Obstacle & Gem Box Clearing: clears Gem Box (+25 Gems) and respawnable regular trees/bushes/
 *    trunks/mushrooms/stones (advancing "Người dọn vườn / Nice and Tidy" + random 0..6 Gems) when
 *    Builders are free — strictly protecting limited seasonal/event obstacles & never spending Gems!
 */
class AutoQuestGemEngine {
    private var lastFullCheckAtMs: Long = 0L

    private val profileBadgeArea = NormRect(0.03f, 0.02f, 0.16f, 0.18f)
    private val seasonBadgeArea = NormRect(0.14f, 0.83f, 0.23f, 0.98f)
    private val modalContentRoi = NormRect(0.08f, 0.14f, 0.92f, 0.92f)
    private val modalTopTabsRoi = NormRect(0.10f, 0.04f, 0.88f, 0.22f)
    private val bottomObjectStripRoi = NormRect(0.18f, 0.68f, 0.84f, 0.96f)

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
            (cfg.autoClaimAchievements || cfg.autoDetectQuests) to (cfg.autoClaimSeasonRewards || (cfg.autoDetectQuests && cfg.scanSeasonChallengesTab))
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

        var remainingFreeBuilders = builders.freeBuilders
        if (shouldCheckGemBox && remainingFreeBuilders >= 1) {
            if (clearGemBoxIfPresent(ctx)) {
                remainingFreeBuilders = (remainingFreeBuilders - 1).coerceAtLeast(0)
            }
        }
        if (shouldCheckObstacles && remainingFreeBuilders >= 1) {
            clearRegularObstaclesIfReady(ctx, freeBuilders = remainingFreeBuilders)
        }
    }

    /**
     * On-demand quest radar scan triggered from the UI ("🔍 Quét nhiệm vụ ngay").
     * Scans Home Achievements, Builder Base Achievements (if enabled), and Season Challenges,
     * updates [BotStateStore.runtime]'s detectedQuests & activeQuestTarget, and returns a concise summary.
     */
    suspend fun scanQuestsNow(ctx: BotExecutionContext): String {
        val cfg = ctx.config.questGem
        BotStateStore.updateRuntime { it.copy(questScanInProgress = true) }
        try {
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
            val topTarget = GemQuestPlanner.pickActiveTarget(merged, cfg)
            return if (merged.isEmpty()) {
                "Không đọc được dòng nhiệm vụ nào — hãy mở sẵn Làng Chính Clash of Clans rồi quét lại."
            } else {
                val actionableCount = merged.count { it.isAutoActionable }
                val targetHint = topTarget?.let {
                    " | Ưu tiên #1: ${it.title} (${it.currentProgress}/${it.targetProgress}, +${it.gemReward} Gem)"
                }.orEmpty()
                "Đã nhận diện ${merged.size} nhiệm vụ ($actionableCount tự cày được)$targetHint"
            }
        } finally {
            BotStateStore.updateRuntime { it.copy(questScanInProgress = false) }
        }
    }

    private fun publishScannedQuests(
        freshQuests: List<GemQuestItem>,
        scannedSources: Set<GemQuestSource>,
        ctx: BotExecutionContext,
    ): List<GemQuestItem> {
        val cfg = ctx.config.questGem
        val existing = BotStateStore.runtime.value.detectedQuests
        val merged = GemQuestParser.mergeDetectedQuests(existing, freshQuests, scannedSources)
        val ranked = GemQuestPlanner.rankQuests(merged, cfg)
        val topTarget = GemQuestPlanner.pickActiveTarget(ranked, cfg)
        BotStateStore.updateDetectedQuests(ranked, topTarget)

        if (ranked.isNotEmpty()) {
            val topStr = topTarget?.let {
                " | Mục tiêu #1: ${it.title} (${it.currentProgress}/${it.targetProgress} • ${it.progressPercent}% • +${it.gemReward} Gem)"
            }.orEmpty()
            BotStateStore.log(
                "Radar Gem: phát hiện ${ranked.size} nhiệm vụ (${ranked.count { it.isAutoActionable }} tự cày)$topStr",
                LogLevel.SUCCESS,
            )
        }
        return ranked
    }

    /**
     * Opens Player Profile (top-left XP badge), scans & scrolls through Home Village Thành tích
     * (and optionally Builder Base Thành tích), claims verified green buttons, and parses all
     * uncompleted Gem achievements with progress & rewards.
     */
    private suspend fun scanAndClaimProfileAchievements(
        ctx: BotExecutionContext,
        allowClaim: Boolean,
        collectQuests: Boolean,
        scanBuilderTab: Boolean,
    ): Pair<List<GemQuestItem>, Set<GemQuestSource>> {
        val cal = ctx.calibration
        BotStateStore.setAction("Quét & nhận Thành tích Gem...", GameScreenState.QUEST_MENU_OPEN)
        ctx.tap(cal.profileBadgeButton, delayAfter = false)
        ctx.sleep(720L)

        val collected = mutableListOf<GemQuestItem>()
        val scannedSources = mutableSetOf<GemQuestSource>()
        var totalClaimed = 0
        var totalGems = 0

        // 1. Scan Home Village Achievements ("Làng Chính")
        val (homeQuests, homeClaimed, homeGems) = scanCurrentAchievementList(
            ctx = ctx,
            source = GemQuestSource.HOME_ACHIEVEMENT,
            allowClaim = allowClaim,
            collectQuests = collectQuests,
            maxPages = 5,
        )
        collected.addAll(homeQuests)
        scannedSources.add(GemQuestSource.HOME_ACHIEVEMENT)
        totalClaimed += homeClaimed
        totalGems += homeGems

        // 2. Optionally switch to Builder Base Achievements ("Căn cứ Thợ xây") inside the same Profile modal!
        if (scanBuilderTab) {
            val builderTabPt = ctx.withFrame { frame ->
                val tabOcr = ctx.ocrEngine.recognizeRoi(frame, modalTopTabsRoi, enhance = true)
                tabOcr.lines.firstOrNull { ResourceParser.isBuilderBaseProfileTabText(it.text) }?.center
            }
            if (builderTabPt != null) {
                BotStateStore.setAction("Quét Thành tích Căn cứ Thợ xây...", GameScreenState.QUEST_MENU_OPEN)
                ctx.tap(builderTabPt, delayAfter = false)
                ctx.sleep(620L)
                val (bbQuests, bbClaimed, bbGems) = scanCurrentAchievementList(
                    ctx = ctx,
                    source = GemQuestSource.BUILDER_ACHIEVEMENT,
                    allowClaim = allowClaim,
                    collectQuests = collectQuests,
                    maxPages = 4,
                )
                collected.addAll(bbQuests)
                scannedSources.add(GemQuestSource.BUILDER_ACHIEVEMENT)
                totalClaimed += bbClaimed
                totalGems += bbGems
            }
        }

        if (totalClaimed > 0) {
            val suffix = if (totalGems > 0) " (~+$totalGems Gem)" else ""
            BotStateStore.log("Hoàn tất nhận $totalClaimed mốc Thành tích$suffix!", LogLevel.SUCCESS)
        } else {
            BotStateStore.log("Đã quét Thành tích — chưa có mốc Gem mới cần bấm nhận.", LogLevel.INFO)
        }
        closeModalSafely(ctx)
        return collected to scannedSources
    }

    private suspend fun scanCurrentAchievementList(
        ctx: BotExecutionContext,
        source: GemQuestSource,
        allowClaim: Boolean,
        collectQuests: Boolean,
        maxPages: Int,
    ): Triple<List<GemQuestItem>, Int, Int> {
        val found = mutableListOf<GemQuestItem>()
        var claimed = 0
        var gems = 0
        var lastSignature = ""

        // Page 0 of "Hồ sơ của tôi" is always the player header/troops — swipe down once immediately to reach Achievements!
        ctx.swipe(
            from = NormPoint(0.50f, 0.80f),
            to = NormPoint(0.50f, 0.24f),
            durationMs = 320L,
        )
        ctx.sleep(420L)

        for (page in 0 until maxPages) {
            ctx.ensureRunning()
            val scanResult = ctx.withFrame { frame ->
                val ocr = ctx.ocrEngine.recognizeRoi(frame, modalContentRoi, enhance = true)
                val sig = ocr.lines.take(8).joinToString("|") { it.text.trim() }
                val buttons = if (allowClaim) {
                    ResourceParser.findSafeClaimButtons(ocr.lines) { line ->
                        ImageAnalyzer.isGreenActionButton(frame, line.bounds)
                    }
                } else {
                    emptyList()
                }
                val parsedQuests = if (collectQuests) {
                    GemQuestParser.parseQuestsFromOcrLines(ocr.lines, source)
                } else {
                    emptyList()
                }
                Triple(sig, buttons, parsedQuests)
            } ?: break

            val (sig, claimButtons, parsedQuests) = scanResult
            if (parsedQuests.isNotEmpty()) {
                for (q in parsedQuests) {
                    val idx = found.indexOfFirst { it.id == q.id }
                    if (idx < 0) found.add(q) else if (q.gemReward > found[idx].gemReward) found[idx] = q
                }
            }

            if (claimButtons.isNotEmpty()) {
                for (btn in claimButtons) {
                    ctx.ensureRunning()
                    ctx.tap(btn.tapPoint, delayAfter = false)
                    ctx.sleep(480L)
                    claimed++
                    gems += btn.estimatedGems
                    val gemTag = if (btn.estimatedGems > 0) " (+${btn.estimatedGems} Gem)" else ""
                    BotStateStore.log("Đã nhận thưởng Thành tích$gemTag!", LogLevel.SUCCESS)
                }
                BotStateStore.updateStats { s ->
                    s.copy(
                        questsClaimed = s.questsClaimed + claimButtons.size,
                        gemsEarned = s.gemsEarned + claimButtons.sumOf { it.estimatedGems },
                    )
                }
            }

            if (page > 0 && sig.isNotBlank() && sig == lastSignature) {
                break
            }
            lastSignature = sig

            if (page + 1 < maxPages) {
                ctx.swipe(
                    from = NormPoint(0.50f, 0.80f),
                    to = NormPoint(0.50f, 0.26f),
                    durationMs = 340L,
                )
                ctx.sleep(400L)
            }
        }
        return Triple(found, claimed, gems)
    }

    /**
     * Opens Season / Starter Challenges (blue shield badge beside Attack):
     * 1. Optionally scans the "Thử thách" / "Challenges" tab to detect daily & active tasks.
     * 2. Switches to "Phần thưởng" / "Rewards" tab and claims every verified FREE green "Nhận" button
     *    (strictly skipping Gold Pass & paid rows; optionally converting full-storage items to Gems).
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
        ctx.sleep(760L)

        val seasonQuests = mutableListOf<GemQuestItem>()

        // 1. Optional scan of active "Thử thách" / "Challenges" tab
        if (scanChallengesTab) {
            val challengesTabPt = ctx.withFrame { frame ->
                val tabOcr = ctx.ocrEngine.recognizeRoi(frame, modalTopTabsRoi, enhance = true)
                tabOcr.lines.firstOrNull { ResourceParser.isChallengesTabText(it.text) }?.center
            }
            if (challengesTabPt != null) {
                ctx.tap(challengesTabPt, delayAfter = false)
                ctx.sleep(520L)
                for (page in 0..1) {
                    ctx.ensureRunning()
                    val parsed = ctx.withFrame { frame ->
                        val ocr = ctx.ocrEngine.recognizeRoi(frame, modalContentRoi, enhance = true)
                        GemQuestParser.parseQuestsFromOcrLines(ocr.lines, GemQuestSource.SEASON_CHALLENGE)
                    }.orEmpty()
                    for (q in parsed) {
                        if (seasonQuests.none { it.id == q.id }) seasonQuests.add(q)
                    }
                    if (page == 0) {
                        ctx.swipe(
                            from = NormPoint(0.50f, 0.78f),
                            to = NormPoint(0.50f, 0.30f),
                            durationMs = 320L,
                        )
                        ctx.sleep(380L)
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
                ctx.sleep(520L)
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
            } else {
                BotStateStore.log("Đã kiểm tra Thử thách Mùa — chưa có phần thưởng miễn phí mới.", LogLevel.INFO)
            }
        }

        closeModalSafely(ctx)
        return seasonQuests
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
     * around the zoomed-out Home Village to progress "Người dọn vườn / Nice and Tidy" & farm 0..6 Gems!
     * Strictly protects special/event/seasonal obstacles and NEVER spends Gems or red costs.
     */
    private suspend fun clearRegularObstaclesIfReady(
        ctx: BotExecutionContext,
        freeBuilders: Int,
    ) {
        val cfg = ctx.config.questGem
        val cal = ctx.calibration
        val maxToClear = minOf(cfg.maxObstaclesPerCycle.coerceIn(1, 5), freeBuilders.coerceAtLeast(0))
        if (maxToClear <= 0) return

        val maxCost = cfg.maxObstacleClearCost.coerceIn(250L, 100_000L)
        ctx.zoomOutCamera()
        ctx.sleep(220L)

        val candidates = ctx.withFrame { frame ->
            ImageAnalyzer.findClearableObstaclePoints(frame, maxPoints = 6)
        }.orEmpty()
        if (candidates.isEmpty()) return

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
                BotStateStore.setAction("Dọn '$obsName' kiếm Gem & Thành tích...", GameScreenState.HOME_VILLAGE)
                ctx.tap(removePt, delayAfter = false)
                ctx.sleep(650L)
                ctx.tap(cal.dismissAreaPoint, delayAfter = false)
                ctx.sleep(300L)

                clearedCount++
                BotStateStore.updateStats { s ->
                    s.copy(obstaclesCleared = s.obstaclesCleared + 1)
                }
                val costTag = if (obsCost > 0L) " ($obsCost)" else ""
                BotStateStore.log("Đã cho Thợ dọn '$obsName'$costTag — cày Thành tích Người dọn vườn & kiếm Gem!", LogLevel.SUCCESS)
            } else {
                ctx.tap(cal.dismissAreaPoint, delayAfter = false)
                ctx.sleep(240L)
            }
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
}
