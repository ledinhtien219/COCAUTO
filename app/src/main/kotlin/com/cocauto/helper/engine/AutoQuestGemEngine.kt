package com.cocauto.helper.engine

import com.cocauto.helper.model.BotStateStore
import com.cocauto.helper.model.BuilderStatus
import com.cocauto.helper.model.CurrencyType
import com.cocauto.helper.model.GameScreenState
import com.cocauto.helper.model.LogLevel
import com.cocauto.helper.model.NormPoint
import com.cocauto.helper.model.NormRect
import com.cocauto.helper.vision.ImageAnalyzer
import com.cocauto.helper.vision.ResourceParser

/**
 * Automates safe FREE Gem & Quest reward collection in Clash of Clans:
 * 1. Achievements (Profile -> Thành tích -> green "Nhận thưởng" / "Claim" buttons)
 * 2. Season / Starter Challenges (Shield badge -> "Phần thưởng" / "Rewards" -> free green "Nhận" buttons,
 *    strictly rejecting Gold Pass / paid offers, optionally converting full-storage items to free Gems)
 * 3. Gem Box ("Hộp Ngọc", +25 Gems) clearing when a Builder is free (strict OCR confirmation before removing!)
 *
 * All standard quest objectives (raids, loot, stars, building/wall/lab upgrades, resource collection)
 * are continuously completed automatically by HomeFarmEngine + AutoUpgradeEngine + BuilderBaseFarmEngine.
 */
class AutoQuestGemEngine {
    private var lastFullCheckAtMs: Long = 0L

    private val profileBadgeArea = NormRect(0.03f, 0.02f, 0.16f, 0.18f)
    private val seasonBadgeArea = NormRect(0.14f, 0.83f, 0.23f, 0.98f)
    private val modalContentRoi = NormRect(0.08f, 0.14f, 0.92f, 0.92f)
    private val modalTopTabsRoi = NormRect(0.10f, 0.04f, 0.88f, 0.18f)
    private val bottomObjectStripRoi = NormRect(0.18f, 0.68f, 0.84f, 0.96f)

    suspend fun runQuestGemCycle(
        ctx: BotExecutionContext,
        builders: BuilderStatus,
    ) {
        val cfg = ctx.config.questGem
        if (!cfg.enabled) return
        if (!cfg.autoClaimAchievements && !cfg.autoClaimSeasonRewards && !cfg.autoClearGemBox) return

        val now = System.currentTimeMillis()
        val intervalMs = cfg.checkIntervalMinutes.coerceIn(2, 120) * 60_000L
        val intervalDue = (lastFullCheckAtMs == 0L) || (now - lastFullCheckAtMs >= intervalMs)

        // Even between intervals, detect red notification badges on Profile / Season Challenges in 0 extra OCR!
        val badgeCheck = if (!intervalDue) {
            ctx.withFrame { frame ->
                val hasProfileRed = cfg.autoClaimAchievements && ImageAnalyzer.hasRedNotificationBadge(frame, profileBadgeArea)
                val hasSeasonRed = cfg.autoClaimSeasonRewards && ImageAnalyzer.hasRedNotificationBadge(frame, seasonBadgeArea)
                hasProfileRed to hasSeasonRed
            } ?: (false to false)
        } else {
            cfg.autoClaimAchievements to cfg.autoClaimSeasonRewards
        }

        val shouldCheckAchievements = cfg.autoClaimAchievements && (intervalDue || badgeCheck.first)
        val shouldCheckSeason = cfg.autoClaimSeasonRewards && (intervalDue || badgeCheck.second)
        val shouldCheckGemBox = cfg.autoClearGemBox && intervalDue && builders.isValid && builders.freeBuilders >= 1

        if (!shouldCheckAchievements && !shouldCheckSeason && !shouldCheckGemBox) return
        if (intervalDue) {
            lastFullCheckAtMs = now
        }

        if (shouldCheckAchievements) {
            claimProfileAchievements(ctx)
        }
        if (shouldCheckSeason) {
            claimSeasonChallenges(ctx)
        }
        if (shouldCheckGemBox) {
            clearGemBoxIfPresent(ctx)
        }
    }

    /**
     * Opens Player Profile (top-left XP badge), scans & scrolls through Thành tích / Achievements,
     * and taps every verified green "Nhận thưởng" / "Claim" button to collect free Gems.
     */
    private suspend fun claimProfileAchievements(ctx: BotExecutionContext) {
        val cal = ctx.calibration
        BotStateStore.setAction("Kiểm tra Thành tích nhận Gem...", GameScreenState.QUEST_MENU_OPEN)
        ctx.tap(cal.profileBadgeButton, delayAfter = false)
        ctx.sleep(720L)

        var totalClaimed = 0
        var totalGems = 0
        var lastSignature = ""

        // Page 0 of "Hồ sơ của tôi" is always the player header/troops — swipe down once immediately to reach Achievements!
        ctx.swipe(
            from = NormPoint(0.50f, 0.80f),
            to = NormPoint(0.50f, 0.24f),
            durationMs = 320L,
        )
        ctx.sleep(420L)

        // Scan up to 5 pages of Thành tích Làng Chính & Căn cứ Thợ xây
        for (page in 0..4) {
            ctx.ensureRunning()
            val scanResult = ctx.withFrame { frame ->
                val ocr = ctx.ocrEngine.recognizeRoi(frame, modalContentRoi, enhance = true)
                val sig = ocr.lines.take(8).joinToString("|") { it.text.trim() }
                val buttons = ResourceParser.findSafeClaimButtons(ocr.lines) { line ->
                    ImageAnalyzer.isGreenActionButton(frame, line.bounds)
                }
                sig to buttons
            } ?: break

            val (sig, claimButtons) = scanResult
            if (claimButtons.isNotEmpty()) {
                for (btn in claimButtons) {
                    ctx.ensureRunning()
                    ctx.tap(btn.tapPoint, delayAfter = false)
                    ctx.sleep(480L)
                    totalClaimed++
                    totalGems += btn.estimatedGems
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

            if (page < 4) {
                ctx.swipe(
                    from = NormPoint(0.50f, 0.80f),
                    to = NormPoint(0.50f, 0.26f),
                    durationMs = 340L,
                )
                ctx.sleep(400L)
            }
        }

        if (totalClaimed > 0) {
            val suffix = if (totalGems > 0) " (~+$totalGems Gem)" else ""
            BotStateStore.log("Hoàn tất nhận $totalClaimed mốc Thành tích$suffix!", LogLevel.SUCCESS)
        } else {
            BotStateStore.log("Đã quét Thành tích — chưa có mốc Gem mới cần nhận.", LogLevel.INFO)
        }
        closeModalSafely(ctx)
    }

    /**
     * Opens Season / Starter Challenges (blue shield badge beside Attack), switches to "Phần thưởng" /
     * "Rewards" tab, and claims every verified FREE green "Nhận" / "Claim" button (strictly skipping
     * Gold Pass & paid rows). Optionally converts full-storage magic items to free Gems.
     */
    private suspend fun claimSeasonChallenges(ctx: BotExecutionContext) {
        val cal = ctx.calibration
        val cfg = ctx.config.questGem
        BotStateStore.setAction("Kiểm tra Thử thách Mùa nhận thưởng...", GameScreenState.QUEST_MENU_OPEN)
        ctx.tap(cal.seasonChallengesButton, delayAfter = false)
        ctx.sleep(760L)

        // Ensure we are on the "Phần thưởng" / "Rewards" tab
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
                    // Handle optional "Storage full -> Sell for X Gems?" popup safely!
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
                // Scroll Season Rewards track horizontally to reveal more claimable free milestones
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
        closeModalSafely(ctx)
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
    private suspend fun clearGemBoxIfPresent(ctx: BotExecutionContext) {
        val cal = ctx.calibration
        val candidates = ctx.withFrame { frame ->
            ImageAnalyzer.findGemBoxPoints(frame, maxPoints = 4)
        }.orEmpty()
        if (candidates.isEmpty()) return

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
                    )
                }
                BotStateStore.log("Đã cho Thợ dọn Hộp Ngọc (+25 Gem miễn phí)!", LogLevel.SUCCESS)
                return
            } else {
                // Not a Gem Box — deselect cleanly and inspect next candidate
                ctx.tap(cal.dismissAreaPoint, delayAfter = false)
                ctx.sleep(250L)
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
