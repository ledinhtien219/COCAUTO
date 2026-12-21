package com.cocauto.helper.engine

import com.cocauto.helper.model.BotStateStore
import com.cocauto.helper.model.GameScreenState
import com.cocauto.helper.model.LogLevel
import com.cocauto.helper.model.NormPoint
import com.cocauto.helper.model.NormRect
import com.cocauto.helper.vision.AutoTroopBarDetector
import com.cocauto.helper.vision.ImageAnalyzer
import com.cocauto.helper.vision.ResourceParser

/**
 * Automates Builder Base ("Căn cứ Thợ xây") farming & quest hunting with full visual verification:
 * - Guaranteed pan-to-coastline Master Builder Boat travel (dodging 2026 bottom-left HUD icons!)
 * - Strict visual verification of Builder Base arrival (nocturnal teal grass + 2-bar Gem HUD)
 * - OCR-verified "Bắt đầu tấn công -> Tìm ngay!" matchmaking (NEVER taps Edit Army / Home menus!)
 * - Live troop bar detection (AutoTroopBarDetector) + perimeter deployment + Hero/Troop ability cycling
 * - Safe abort & modal cleanup if matchmaking fails or times out
 */
class BuilderBaseFarmEngine {

    private val bbAttackModalRoi = NormRect(0.20f, 0.12f, 0.84f, 0.82f)
    private val bbFindNowRoi = NormRect(0.54f, 0.50f, 0.84f, 0.78f)

    suspend fun switchToBuilderBase(ctx: BotExecutionContext): Boolean {
        val alreadyOnBuilder = ctx.withFrame { frame -> ImageAnalyzer.isBuilderBaseVillage(frame) } ?: false
        if (alreadyOnBuilder) return true

        BotStateStore.setAction("Di chuyển thuyền sang Căn cứ Thợ xây...", GameScreenState.HOME_VILLAGE)
        ctx.zoomOutCamera()
        ctx.sleep(260L)

        // Pan southwest shoreline into open view so the 2026 bottom-left Events HUD never covers the boat!
        val panAttempts = listOf(
            NormPoint(0.32f, 0.74f) to NormPoint(0.76f, 0.24f),
            NormPoint(0.28f, 0.76f) to NormPoint(0.80f, 0.22f),
        )
        val fallbackBoatPoints = listOf(
            NormPoint(0.260f, 0.620f),
            NormPoint(0.245f, 0.680f),
        )

        for (attempt in panAttempts.indices) {
            ctx.ensureRunning()
            val (from, to) = panAttempts[attempt]
            ctx.swipe(from = from, to = to, durationMs = 400L)
            ctx.sleep(560L)

            val detectedBoat = ctx.withFrame { frame -> ImageAnalyzer.findBuilderBoatPoint(frame, isReturnBoat = false) }
            val tapPt = detectedBoat ?: fallbackBoatPoints[attempt]
            if (detectedBoat != null) {
                BotStateStore.log("⛵ Nhận diện đúng thuyền Thợ xây tại (${"%.2f".format(tapPt.x)}, ${"%.2f".format(tapPt.y)})!", LogLevel.INFO)
            }
            ctx.tap(tapPt, delayAfter = false)
            ctx.sleep(2_800L)

            val arrived = ctx.withFrame { frame -> ImageAnalyzer.isBuilderBaseVillage(frame) } ?: false
            if (arrived) {
                BotStateStore.log("⛵ Đã sang tới Căn cứ Thợ xây!", LogLevel.SUCCESS)
                ctx.zoomOutCamera()
                ctx.sleep(350L)
                return true
            }
            closeAnyStrayModal(ctx)
        }

        BotStateStore.log("Không thấy thuyền sang Căn cứ Thợ xây — hủy chuyến đi để tránh bấm nhầm Làng Chính!", LogLevel.WARN)
        return false
    }

    suspend fun switchBackToHomeVillage(ctx: BotExecutionContext): Boolean {
        val stillOnBuilder = ctx.withFrame { frame -> ImageAnalyzer.isBuilderBaseVillage(frame) } ?: false
        if (!stillOnBuilder) return true

        BotStateStore.setAction("Đi thuyền quay lại Làng Chính...", GameScreenState.BUILDER_BASE)
        ctx.zoomOutCamera()
        ctx.sleep(260L)

        // Pan northeast dock into wide-open ocean view clear of top-right resource bars!
        val panAttempts = listOf(
            NormPoint(0.70f, 0.26f) to NormPoint(0.34f, 0.70f),
            NormPoint(0.74f, 0.24f) to NormPoint(0.30f, 0.74f),
        )
        val returnBoatCandidates = listOf(
            NormPoint(0.739f, 0.333f),
            NormPoint(0.725f, 0.355f),
        )

        for (attempt in panAttempts.indices) {
            ctx.ensureRunning()
            val (from, to) = panAttempts[attempt]
            ctx.swipe(from = from, to = to, durationMs = 400L)
            ctx.sleep(560L)

            val detectedReturn = ctx.withFrame { frame -> ImageAnalyzer.findBuilderBoatPoint(frame, isReturnBoat = true) }
            val tapPt = detectedReturn ?: returnBoatCandidates[attempt]
            ctx.tap(tapPt, delayAfter = false)
            ctx.sleep(2_800L)

            val backHome = ctx.withFrame { frame -> !ImageAnalyzer.isBuilderBaseVillage(frame) } ?: true
            if (backHome) {
                BotStateStore.log("⛵ Đã quay lại Làng Chính!", LogLevel.SUCCESS)
                return true
            }
            closeAnyStrayModal(ctx)
        }

        BotStateStore.log("Chưa quay về được Làng Chính sau 2 lượt chạm thuyền.", LogLevel.WARN)
        return false
    }

    suspend fun runBuilderBaseCycle(
        ctx: BotExecutionContext,
        travelFromHome: Boolean,
        overrideRounds: Int? = null,
        forceFullDestruction: Boolean = false,
    ): Boolean {
        val cfg = ctx.config.builderBase
        if (travelFromHome) {
            val arrived = switchToBuilderBase(ctx)
            if (!arrived) return false
        } else {
            val onBuilder = ctx.withFrame { frame -> ImageAnalyzer.isBuilderBaseVillage(frame) } ?: false
            if (!onBuilder) {
                val arrived = switchToBuilderBase(ctx)
                if (!arrived) return false
            }
        }

        if (cfg.collectResources) {
            collectBuilderResources(ctx)
        }
        if (cfg.activateClockTower) {
            tryActivateClockTower(ctx)
        }

        val rounds = (overrideRounds ?: cfg.attacksPerCycle).coerceIn(1, 30)
        var completedRounds = 0
        for (round in 1..rounds) {
            ctx.ensureRunning()
            val onBuilder = ctx.withFrame { frame -> ImageAnalyzer.isBuilderBaseVillage(frame) } ?: false
            if (!onBuilder) {
                BotStateStore.log("Không còn ở Căn cứ Thợ xây — dừng vòng đánh Thợ xây sớm.", LogLevel.WARN)
                break
            }
            BotStateStore.setAction("Nhà Thợ Xây: trận $round/$rounds", GameScreenState.BUILDER_BASE)
            if (executeSingleBuilderAttack(ctx, forceFullDestruction = forceFullDestruction)) {
                completedRounds++
            }
            ctx.sleep(1_400L)
        }

        if (travelFromHome) {
            switchBackToHomeVillage(ctx)
        }
        return completedRounds > 0
    }

    private suspend fun collectBuilderResources(ctx: BotExecutionContext) {
        BotStateStore.setAction("Thu hoạch tài nguyên Nhà Thợ Xây", GameScreenState.BUILDER_BASE)
        val bubbles = ctx.withFrame { frame ->
            ImageAnalyzer.findCollectorBubblePoints(frame, maxPoints = 8)
        }.orEmpty()
        for (pt in bubbles) {
            ctx.tap(pt, delayAfter = false)
            ctx.sleep(160L)
        }
        ctx.tap(ctx.calibration.dismissAreaPoint, delayAfter = false)
        ctx.sleep(200L)
    }

    private suspend fun tryActivateClockTower(ctx: BotExecutionContext) {
        val cal = ctx.calibration
        BotStateStore.setAction("Kiểm tra tăng tốc Tháp Đồng Hồ", GameScreenState.BUILDER_BASE)
        ctx.tap(cal.bbClockTowerPoint, delayAfter = false)
        ctx.sleep(500L)
        // Verify OCR actually mentions Clock Tower / Boost before tapping!
        val boostBtn = ctx.withFrame { frame ->
            val ocr = ctx.ocrEngine.recognizeRoi(frame, NormRect(0.20f, 0.72f, 0.80f, 0.96f), enhance = true)
            val norm = ResourceParser.normalizeForMatch(ocr.fullText)
            if (!norm.contains("dong ho") && !norm.contains("clock") && !norm.contains("tang toc") && !norm.contains("boost")) {
                return@withFrame null
            }
            ocr.lines.firstOrNull { line ->
                val ln = ResourceParser.normalizeForMatch(line.text)
                ln.contains("tang toc") || ln.contains("boost")
            }?.center
        }
        if (boostBtn != null) {
            ctx.tap(boostBtn, delayAfter = false)
            ctx.sleep(500L)
            val confirmFree = ctx.withFrame { frame ->
                val dlg = ctx.ocrEngine.recognizeRoi(frame, cal.dialogCenterRoi, enhance = true)
                dlg.lines.firstOrNull { line ->
                    val ln = ResourceParser.normalizeForMatch(line.text)
                    (ln.contains("mien phi") || ln.contains("free") || ln.contains("tang toc") || ln.contains("boost")) &&
                        ImageAnalyzer.isGreenActionButton(frame, line.bounds)
                }?.center
            }
            if (confirmFree != null) {
                ctx.tap(confirmFree, delayAfter = false)
                ctx.sleep(450L)
                BotStateStore.log("⏱️ Đã kích hoạt tăng tốc Tháp Đồng Hồ miễn phí!", LogLevel.SUCCESS)
            }
        }
        closeAnyStrayModal(ctx)
    }

    private suspend fun executeSingleBuilderAttack(
        ctx: BotExecutionContext,
        forceFullDestruction: Boolean = false,
    ): Boolean {
        val cfg = ctx.config.builderBase
        val cal = ctx.calibration

        // 1. Tap Builder Base Attack ("CHIẾN ĐẤU") button
        ctx.tap(cal.bbAttackButton, delayAfter = false)
        ctx.sleep(850L)

        // 2. Strictly verify the "Bắt đầu tấn công" modal opened AND locate green "Tìm ngay!" / "Find Now!" via OCR!
        val findNowTap = ctx.withFrame { frame ->
            val modalOcr = ctx.ocrEngine.recognizeRoi(frame, bbAttackModalRoi, enhance = true)
            val normModal = ResourceParser.normalizeForMatch(modalOcr.fullText)
            val isBuilderAttackModal = normModal.contains("bat dau tan cong") ||
                normModal.contains("start attack") ||
                normModal.contains("tim ngay") ||
                normModal.contains("find now") ||
                normModal.contains("binh linh cua ban")
            if (!isBuilderAttackModal) {
                return@withFrame null
            }
            val exactBtn = modalOcr.lines
                .filter { it.bounds.centerX in 0.54f..0.84f && it.bounds.centerY in 0.50f..0.78f }
                .firstOrNull { line ->
                    val ln = ResourceParser.normalizeForMatch(line.text)
                    (ln.contains("tim ngay") || ln.contains("find now") || ln.contains("tan cong") || ln.contains("attack")) &&
                        ImageAnalyzer.isGreenActionButton(frame, line.bounds)
                }?.center
            exactBtn ?: cal.bbFindNowButton
        }

        if (findNowTap == null) {
            BotStateStore.log("Không thấy nút 'Tìm ngay!' của Nhà Thợ Xây — đóng hộp thoại tránh bấm nhầm!", LogLevel.WARN)
            closeAnyStrayModal(ctx)
            return false
        }

        BotStateStore.setAction("Nhà Thợ Xây: bấm Tìm ngay!", GameScreenState.ATTACK_MENU)
        ctx.tap(findNowTap, delayAfter = false)
        ctx.sleep(1_400L)

        // 3. Wait up to 55s until Builder Base dark-cloud matchmaking clears into a REAL battle!
        var enteredBattle = false
        val waitDeadline = System.currentTimeMillis() + 55_000L
        while (System.currentTimeMillis() < waitDeadline) {
            ctx.ensureRunning()
            val analysis = ctx.withFrame { frame ->
                ctx.screenDetector.analyzeScreen(frame, cal, BotStateStore.runtime.value.foregroundPackage)
            }
            when (analysis?.state) {
                GameScreenState.BATTLE_ACTIVE, GameScreenState.BATTLE_SCOUT -> {
                    enteredBattle = true
                    break
                }
                GameScreenState.DISCONNECTED_DIALOG -> {
                    analysis.suggestedTapPoint?.let { ctx.tap(it, delayAfter = false) }
                    ctx.sleep(2_500L)
                    return false
                }
                else -> ctx.sleep(650L)
            }
        }

        if (!enteredBattle) {
            BotStateStore.log("Quá thời gian vào trận Nhà Thợ Xây — hủy lượt này an toàn!", LogLevel.WARN)
            closeAnyStrayModal(ctx)
            return false
        }

        // 4. Zoom out & detect REAL live Builder Base troop/hero cards + battlefield edges!
        ctx.zoomOutCamera()
        ctx.sleep(320L)

        val (liveCards, dropPoints) = ctx.withFrame { frame ->
            val cards = AutoTroopBarDetector.detectAvailableCards(frame, cal, ctx.ocrEngine)
            val layout = ImageAnalyzer.analyzeBattleField(frame, cal)
            val edgePts = if (layout.hasDetectedBuildings) {
                val b = layout.baseBounds
                val cx = layout.baseCenter.x
                val cy = layout.baseCenter.y
                when (cfg.deployEdge) {
                    com.cocauto.helper.model.DeployEdge.NW -> List(6) { i ->
                        val t = i / 5f
                        NormPoint(
                            (b.left - 0.03f + (cx - b.left) * t).coerceIn(0.10f, 0.88f),
                            (cy - (cy - b.top + 0.03f) * t).coerceIn(0.10f, 0.78f),
                        )
                    }
                    com.cocauto.helper.model.DeployEdge.NE -> List(6) { i ->
                        val t = i / 5f
                        NormPoint(
                            (cx + (b.right - cx + 0.03f) * t).coerceIn(0.10f, 0.88f),
                            (b.top - 0.03f + (cy - b.top) * t).coerceIn(0.10f, 0.78f),
                        )
                    }
                    com.cocauto.helper.model.DeployEdge.SE -> List(6) { i ->
                        val t = i / 5f
                        NormPoint(
                            (b.right + 0.03f - (b.right - cx) * t).coerceIn(0.10f, 0.88f),
                            (cy + (b.bottom - cy + 0.03f) * t).coerceIn(0.10f, 0.78f),
                        )
                    }
                    com.cocauto.helper.model.DeployEdge.SW -> List(6) { i ->
                        val t = i / 5f
                        NormPoint(
                            (cx - (cx - b.left + 0.03f) * t).coerceIn(0.10f, 0.88f),
                            (b.bottom + 0.03f - (b.bottom - cy) * t).coerceIn(0.10f, 0.78f),
                        )
                    }
                }
            } else {
                cal.edgePoints(cfg.deployEdge, count = 6)
            }
            cards to edgePts
        } ?: (emptyList<com.cocauto.helper.vision.DetectedTroopCard>() to cal.edgePoints(cfg.deployEdge, count = 6))

        BotStateStore.setAction("Thả quân Nhà Thợ Xây (${liveCards.size} ô)...", GameScreenState.BATTLE_ACTIVE)
        // Tap upper-middle portrait (y = 0.880f) so we NEVER hit Builder Base's bottom-right [↓↑] swap icon!
        val deploySlots: List<NormPoint> = if (liveCards.isNotEmpty()) {
            liveCards.map { NormPoint(it.tapPoint.x, 0.880f) }
        } else {
            val total = (cfg.troopSlotCount + 1).coerceIn(4, 8)
            (1..total).map { NormPoint(cal.troopSlotPoint(it, total).x, 0.880f) }
        }

        for ((idx, slotPt) in deploySlots.withIndex()) {
            ctx.ensureRunning()
            ctx.tap(slotPt, delayAfter = false)
            ctx.sleep(110L)
            val dropCount = if (idx == 0) 1 else 5
            for (d in 0 until dropCount) {
                val targetPt = dropPoints[(idx + d) % dropPoints.size]
                ctx.tap(targetPt, delayAfter = false)
                ctx.sleep(80L)
            }
        }

        // 5. Monitor battle, activate Battle Machine & ALL Builder Base troop abilities periodically, and return home cleanly!
        val battleStartMs = System.currentTimeMillis()
        val useFastSurrender = cfg.fastSurrenderMode && !forceFullDestruction
        val limitMs = if (useFastSurrender) {
            cfg.fastSurrenderDelaySec.coerceIn(5, 45) * 1_000L
        } else {
            cfg.maxBattleDurationSec.coerceIn(25, 165) * 1_000L
        }

        val heroSpamIntervalMs = cfg.heroAbilitySpamIntervalSec.coerceIn(3, 15) * 1_000L
        var lastAbilityTapMs = battleStartMs

        while (System.currentTimeMillis() - battleStartMs < limitMs) {
            ctx.ensureRunning()
            val now = System.currentTimeMillis()
            if (now - lastAbilityTapMs >= heroSpamIntervalMs && deploySlots.isNotEmpty()) {
                // Tap Hero (slot 0) + all deployed Builder Base troop slots to trigger active abilities
                // (Battle Machine hammer, Boxer Giant shield, Bomber Big Bomb, Raged Barb, etc.)!
                for (slotPt in deploySlots.take(6)) {
                    ctx.tap(slotPt, delayAfter = false)
                    ctx.sleep(65L)
                }
                lastAbilityTapMs = now
            }

            val analysis = ctx.withFrame { frame ->
                ctx.screenDetector.analyzeScreen(frame, cal, BotStateStore.runtime.value.foregroundPackage)
            }
            when (analysis?.state) {
                GameScreenState.BATTLE_SUMMARY -> {
                    ctx.tap(analysis.suggestedTapPoint ?: cal.returnHomeButton, delayAfter = false)
                    ctx.sleep(1_800L)
                    BotStateStore.updateStats { it.copy(builderBaseAttacks = it.builderBaseAttacks + 1) }
                    BotStateStore.log("⚔️ Hoàn thành 1 trận Căn cứ Thợ xây!", LogLevel.SUCCESS)
                    return true
                }
                GameScreenState.BUILDER_BASE, GameScreenState.HOME_VILLAGE -> {
                    BotStateStore.updateStats { it.copy(builderBaseAttacks = it.builderBaseAttacks + 1) }
                    BotStateStore.log("⚔️ Đã xong trận Căn cứ Thợ xây!", LogLevel.SUCCESS)
                    return true
                }
                GameScreenState.POPUP_DIALOG -> {
                    ctx.tap(analysis.suggestedTapPoint ?: NormPoint(0.50f, 0.85f), delayAfter = false)
                    ctx.sleep(500L)
                }
                else -> ctx.sleep(1_100L)
            }
        }

        // Fast surrender or timeout -> clean verified surrender & return to Builder Base
        ctx.tap(cal.endBattleButton, delayAfter = false)
        ctx.sleep(550L)
        val confirmTap = ctx.withFrame { frame ->
            val dialogOcr = ctx.ocrEngine.recognizeRoi(frame, cal.dialogCenterRoi, enhance = true)
            dialogOcr.lines.firstOrNull { ResourceParser.isConfirmDialogButtonText(it.text) }?.center
        } ?: cal.surrenderConfirmButton
        ctx.tap(confirmTap, delayAfter = false)
        ctx.sleep(1_100L)
        val returnTap = ctx.withFrame { frame ->
            val sumOcr = ctx.ocrEngine.recognizeRoi(frame, cal.returnHomeRoi, enhance = true)
            sumOcr.lines.firstOrNull { ResourceParser.isReturnHomeText(it.text) }?.center
        } ?: cal.returnHomeButton
        ctx.tap(returnTap, delayAfter = false)
        ctx.sleep(1_800L)
        BotStateStore.updateStats { it.copy(builderBaseAttacks = it.builderBaseAttacks + 1) }
        BotStateStore.log(
            if (useFastSurrender) "⚔️ Xong vòng farm nhanh Nhà Thợ Xây." else "⚔️ Kết thúc trận Căn cứ Thợ xây.",
            LogLevel.SUCCESS,
        )
        return true
    }

    private suspend fun closeAnyStrayModal(ctx: BotExecutionContext) {
        val redX = ctx.withFrame { frame -> ImageAnalyzer.findRedCloseButton(frame) }
        if (redX != null) {
            ctx.tap(redX, delayAfter = false)
            ctx.sleep(450L)
        }
        ctx.tap(ctx.calibration.dismissAreaPoint, delayAfter = false)
        ctx.sleep(240L)
    }
}
