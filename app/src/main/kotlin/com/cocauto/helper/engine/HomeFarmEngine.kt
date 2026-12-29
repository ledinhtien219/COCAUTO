package com.cocauto.helper.engine

import com.cocauto.helper.data.ConfigStorage
import com.cocauto.helper.model.BotStateStore
import com.cocauto.helper.model.GameScreenState
import com.cocauto.helper.model.LogLevel
import com.cocauto.helper.model.LootReading
import com.cocauto.helper.model.NormPoint
import com.cocauto.helper.vision.AutoCalibrationEngine
import com.cocauto.helper.vision.AutoTroopBarDetector
import com.cocauto.helper.vision.ImageAnalyzer
import com.cocauto.helper.vision.ResourceParser
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Automates Home Village farming:
 * - Camera zoom-out standardization
 * - Smart collector bubble & Loot Cart harvesting
 * - Matchmaking (Clash Anytime compatible), automatic Battle UI self-calibration, ML Kit OCR enemy loot filtering
 * - Multi-strategy troop/hero/spell deployment & battle completion monitoring
 */
class HomeFarmEngine {
    private var autoCalibratedBattleThisSession = false
    private var zoomedHomeThisSession = false
    private var collectCycleCounter = 0

    suspend fun collectHomeResources(
        ctx: BotExecutionContext,
        forceCollect: Boolean = false,
    ) {
        val cfg = ctx.config.homeFarm
        if (!forceCollect && !cfg.autoCollectResources && !cfg.collectLootCart) return

        // Harvest on 1st cycle and every 3rd cycle thereafter (mines don't refill in 60s -> saves ~5s/battle!)
        val shouldCollectThisCycle = forceCollect || (collectCycleCounter % 3 == 0)
        collectCycleCounter++
        if (!shouldCollectThisCycle) return

        BotStateStore.setAction("Thu hoạch nhanh mỏ tài nguyên", GameScreenState.HOME_VILLAGE)
        if (!zoomedHomeThisSession) {
            ctx.zoomOutCamera()
            zoomedHomeThisSession = true
            ctx.sleep(120L)
        }

        if (cfg.autoCollectResources) {
            val bubblePoints = ctx.withFrame { frame ->
                ImageAnalyzer.findCollectorBubblePoints(frame, maxPoints = 8)
            }.orEmpty()

            if (bubblePoints.isNotEmpty()) {
                BotStateStore.log("Thu hoạch nhanh ${bubblePoints.size} bong bóng tài nguyên...", LogLevel.INFO)
                val steps = bubblePoints.map { NormTouchStep(it, holdMs = 35L, pauseAfterMs = 55L) }
                ctx.executeNormalizedBatch(steps)
            }
        }

        if (cfg.collectLootCart) {
            // Tap Loot Cart area and verify via OCR that a genuine green "Thu thập" / "Collect" dialog opened
            // before tapping — avoids blindly clicking village buildings when no Loot Cart is present!
            ctx.tap(ctx.calibration.lootCartPoint, delayAfter = false)
            ctx.sleep(480L)
            val collectBtn = ctx.withFrame { frame ->
                val dlg = ctx.ocrEngine.recognizeRoi(
                    frame,
                    com.cocauto.helper.model.NormRect(0.20f, 0.18f, 0.80f, 0.86f),
                    enhance = true,
                )
                dlg.lines.firstOrNull { line ->
                    ResourceParser.isCollectTreasuryButtonText(line.text) &&
                        ImageAnalyzer.isGreenActionButton(frame, line.bounds)
                }?.center
            }
            if (collectBtn != null) {
                ctx.tap(collectBtn, delayAfter = false)
                ctx.sleep(420L)
                BotStateStore.log("🛒 Đã thu hoạch Xe cướp (Loot Cart)!", LogLevel.SUCCESS)
            }
            ctx.tap(ctx.calibration.dismissAreaPoint, delayAfter = false)
            ctx.sleep(160L)
        }
    }

    suspend fun runAttackCycle(
        ctx: BotExecutionContext,
        alreadyInAttackMenu: Boolean = false,
        questTargetOverride: com.cocauto.helper.model.GemQuestItem? = null,
        isQuestHunterMode: Boolean = false,
    ) {
        val cfg = ctx.config.homeFarm
        if (!cfg.autoAttack && !isQuestHunterMode) return

        if (!alreadyInAttackMenu) {
            BotStateStore.setAction("Mở menu Chiến đấu", GameScreenState.HOME_VILLAGE)
            ctx.tap(ctx.calibration.homeAttackButton, delayAfter = false)
            ctx.sleep(420L)
        }

        // Single-pass OCR navigation: Battle Hub (LEFT "Tìm Trận đấu" Normal Farm) -> Army Confirm ("Tấn công!") -> Shield/Confirm popup -> Clouds
        for (step in 1..6) {
            ctx.ensureRunning()
            val menuResult = ctx.withFrame { frame ->
                val analysis = ctx.screenDetector.analyzeScreen(
                    frame,
                    ctx.calibration,
                    BotStateStore.runtime.value.foregroundPackage,
                )
                if (analysis.state == GameScreenState.SEARCHING_CLOUDS || analysis.state == GameScreenState.BATTLE_SCOUT) {
                    return@withFrame Triple(analysis.state, "", null as NormPoint?)
                }

                // Reuse lines already recognized by single-pass analyzeScreen (ZERO second OCR pass!)
                val lines = analysis.fullLines

                // 1. Handle Shield Warning OR "Xác nhận tấn công" (Confirm Attack) modal dialogs cleanly!
                val centerDialogText = lines
                    .filter { it.bounds.centerX in 0.18f..0.82f && it.bounds.centerY in 0.16f..0.80f }
                    .joinToString(" ") { it.text }
                val normCenter = ResourceParser.normalizeForMatch(centerDialogText)
                val isConfirmAttackPopup = (
                    normCenter.contains("xac nhan tan cong") ||
                        normCenter.contains("confirm attack") ||
                        (normCenter.contains("san sang") && normCenter.contains("luot tan cong"))
                    ) && (normCenter.contains("huy") || normCenter.contains("cancel"))

                if (ResourceParser.isShieldWarningDialogText(centerDialogText) || isConfirmAttackPopup) {
                    val confirmBtn = lines
                        .filter { it.bounds.centerY in 0.50f..0.78f && it.bounds.centerX in 0.45f..0.75f }
                        .firstOrNull {
                            ResourceParser.isConfirmDialogButtonText(it.text) ||
                                ResourceParser.normalizeForMatch(it.text).contains("tan cong") ||
                                ResourceParser.normalizeForMatch(it.text).contains("attack")
                        }
                    val reason = if (isConfirmAttackPopup) "Xác nhận tấn công!" else "Xác nhận tắt Khiên"
                    return@withFrame Triple(analysis.state, reason, confirmBtn?.center ?: NormPoint(0.585f, 0.655f))
                }

                // 2. Find LEFTMOST Normal Farm "Tìm Trận đấu" / "Find a Match" (x < 0.46 so we NEVER enter Ranked Battle!),
                //    or "Tấn công!" on the Army Confirm screen ("Quân đội của tôi").
                val lowerLines = lines
                    .filter { it.bounds.centerY > 0.44f }
                    .sortedBy { it.bounds.centerX }
                val normalFindMatches = lowerLines.filter { line ->
                    val n = ResourceParser.normalizeForMatch(line.text)
                    n.contains("tim tran") || n.contains("find a match") || n.contains("tim doi thu") || n.contains("find now")
                }
                val findLine = normalFindMatches.firstOrNull { it.bounds.centerX < 0.46f }
                    ?: normalFindMatches.firstOrNull()
                    ?: lowerLines.firstOrNull { line ->
                        ResourceParser.isAttackMenuText(line.text)
                    }
                    ?: lines.sortedBy { it.bounds.centerX }.firstOrNull { line ->
                        ResourceParser.isAttackMenuText(line.text)
                    }

                // On Army Confirm ("Quân đội của tôi") screen, abort ONLY if army is literally empty (0/N)!
                val isArmyConfirmStep = findLine != null && (
                    ResourceParser.normalizeForMatch(findLine.text).contains("tan cong") ||
                        ResourceParser.normalizeForMatch(findLine.text).startsWith("attack")
                    )
                if (isArmyConfirmStep) {
                    val armyCap = ResourceParser.parseArmyCampCapacity(lines)
                    if (armyCap != null && armyCap.first <= 0) {
                        return@withFrame Triple(analysis.state, "EMPTY_ARMY:${armyCap.first}/${armyCap.second}", null as NormPoint?)
                    }
                }

                Triple(analysis.state, findLine?.text?.trim().orEmpty(), findLine?.center)
            }

            if (menuResult == null) break
            val (state, label, tapPt) = menuResult
            if (label.startsWith("EMPTY_ARMY:")) {
                val capStr = label.removePrefix("EMPTY_ARMY:")
                BotStateStore.log("Trại lính đang trống ($capStr) — tạm chờ có quân rồi chiến!", LogLevel.WARN)
                BotStateStore.setAction("Chưa có quân ($capStr) — chờ đủ quân", GameScreenState.ATTACK_MENU)
                ctx.tap(NormPoint(0.945f, 0.065f), delayAfter = false)
                ctx.sleep(500L)
                return
            }
            if (state == GameScreenState.SEARCHING_CLOUDS || state == GameScreenState.BATTLE_SCOUT) {
                break
            }

            if (tapPt != null) {
                BotStateStore.setAction("Bấm '$label' (bước $step)", GameScreenState.ATTACK_MENU)
                BotStateStore.log("Menu Chiến đấu -> bấm '$label'", LogLevel.INFO)
                ctx.tap(tapPt, delayAfter = false)
                val normLabel = ResourceParser.normalizeForMatch(label)
                if (normLabel.contains("tan cong") || normLabel == "attack!") {
                    // Wait slightly longer after "Tấn công!" to enter clouds OR catch a Shield/Confirm popup on next step!
                    ctx.sleep(720L)
                } else {
                    ctx.sleep(580L)
                }
            } else if (step == 1) {
                BotStateStore.setAction("Bấm Tìm trận (tọa độ chuẩn)", GameScreenState.ATTACK_MENU)
                ctx.tap(ctx.calibration.findMatchButton, delayAfter = false)
                ctx.sleep(620L)
            } else if (step <= 4) {
                // Wait cleanly while Army Confirm ("Quân đội của tôi") or clouds transition finishes
                ctx.sleep(520L)
            } else {
                break
            }
        }

        handleCurrentScoutAndAttack(ctx, questTargetOverride = questTargetOverride, isQuestHunterMode = isQuestHunterMode)
    }

    /**
     * Evaluates enemy base(s) starting from Battle Scout / Clouds, deploys available troops once
     * a base matches loot thresholds, and monitors battle completion until Return Home.
     */
    suspend fun handleCurrentScoutAndAttack(
        ctx: BotExecutionContext,
        questTargetOverride: com.cocauto.helper.model.GemQuestItem? = null,
        isQuestHunterMode: Boolean = false,
    ) {
        val cfg = ctx.config.homeFarm
        val activeQuest = questTargetOverride ?: BotStateStore.runtime.value.activeQuestTarget
        val (effectiveCfg, questFilterBanner) = GemQuestPlanner.buildTailoredHomeFarmConfig(
            base = cfg,
            questConfig = ctx.config.questGem,
            activeTarget = activeQuest,
            isQuestHunterMode = isQuestHunterMode,
        )
        val matchedLoot = searchForTargetBase(ctx, effectiveCfg, questFilterBanner) ?: return

        BotStateStore.setAction("Đang đánh nhà mục tiêu!", GameScreenState.BATTLE_ACTIVE)
        val attackReason = if (effectiveCfg.attackWhenArmyReady) {
            "Đủ quân — chiến ngay! (Vàng ${formatK(matchedLoot.gold)} | Dầu ${formatK(matchedLoot.elixir)} | DE ${matchedLoot.darkElixir})"
        } else {
            "Tìm thấy nhà đạt chuẩn: Vàng ${formatK(matchedLoot.gold)} | Dầu ${formatK(matchedLoot.elixir)} | DE ${matchedLoot.darkElixir} — tự đánh!"
        }
        BotStateStore.log(attackReason, LogLevel.SUCCESS)
        DeployStrategyEngine.executeHomeAttack(ctx)

        monitorAndFinishBattle(ctx, matchedLoot, effectiveCfg)

        if (effectiveCfg.postBattleCooldownSec > 0) {
            ctx.sleep(effectiveCfg.postBattleCooldownSec * 1_000L)
        }
    }

    private suspend fun searchForTargetBase(
        ctx: BotExecutionContext,
        effectiveCfg: com.cocauto.helper.model.HomeFarmConfig,
        questFilterBanner: String?,
    ): LootReading? {
        val maxNexts = effectiveCfg.maxNextCount.coerceIn(1, 200)
        if (!questFilterBanner.isNullOrBlank()) {
            BotStateStore.log("🎯 $questFilterBanner", LogLevel.INFO)
        }

        for (attempt in 1..maxNexts) {
            ctx.ensureRunning()
            BotStateStore.setAction("Đang tìm nhà #$attempt/$maxNexts...", GameScreenState.SEARCHING_CLOUDS)

            val scoutAnalysis = waitUntilScoutReady(ctx, timeoutMs = 28_000L)
            if (scoutAnalysis == null) {
                BotStateStore.log("Quá thời gian chờ mây / không vào được màn hình soi nhà.", LogLevel.WARN)
                return null
            }

            // Zero-extra-capture Battle Auto-Calibration from the OCR lines we ALREADY have!
            if (!autoCalibratedBattleThisSession && ctx.config.safety.autoCalibrateScreen && scoutAnalysis.fullLines.isNotEmpty()) {
                val (sw, sh) = ctx.bridgeManager.activeAdbBridge()?.lastCapturedPhysicalSize() ?: (2400 to 1080)
                val calResult = AutoCalibrationEngine.applyDetectedOcr(ctx.calibration, scoutAnalysis.fullLines, sw, sh)
                if (calResult.hasDetections) {
                    autoCalibratedBattleThisSession = true
                    BotStateStore.updateCalibration(calResult.profile)
                    ConfigStorage(ctx.appContext).saveCalibration(calResult.profile)
                    BotStateStore.log("Tự nhận diện màn đánh: ${calResult.detectedItems.joinToString(", ")}", LogLevel.SUCCESS)
                }
            }

            val latestCal = ctx.calibration

            // FAST MODE ("Đủ quân là chiến ngay"): skip all loot/storage/Next conditions and attack Base #1 immediately!
            // Still read enemy Gold/Elixir/DE in parallel on the SAME frame so Session Stats are always accurate!
            if (effectiveCfg.attackWhenArmyReady) {
                val fastPair = ctx.withFrame { frame ->
                    coroutineScope {
                        val cardsDef = async { AutoTroopBarDetector.detectAvailableCards(frame, latestCal, ctx.ocrEngine) }
                        val lootDef = async {
                            val pre = scoutAnalysis.preParsedLoot?.takeIf { it.isValid }
                            if (pre != null) {
                                pre
                            } else {
                                val primary = ctx.screenDetector.readEnemyLoot(frame, latestCal)
                                if (primary.isValid) {
                                    primary
                                } else {
                                    val fallbackOcr = ctx.ocrEngine.recognizeRoi(
                                        frame = frame,
                                        roi = com.cocauto.helper.model.NormRect(0.01f, 0.085f, 0.30f, 0.36f),
                                        enhance = true,
                                    )
                                    ResourceParser.parseEnemyLootLines(fallbackOcr.lines)
                                }
                            }
                        }
                        cardsDef.await() to lootDef.await()
                    }
                }
                val liveCards = DeployStrategyEngine.filterDeployableUnits(fastPair?.first.orEmpty())
                val quickLoot = fastPair?.second ?: scoutAnalysis.preParsedLoot ?: LootReading()
                if (liveCards.isEmpty()) {
                    BotStateStore.log("Không thấy quân trên thanh thả lính — quay về làng chờ có quân.", LogLevel.WARN)
                    tapDynamicEndBattleButton(ctx)
                    ctx.sleep(900L)
                    return null
                }
                BotStateStore.updateStats { it.copy(lastScannedLoot = quickLoot) }
                BotStateStore.setAction(
                    "Đủ quân (${liveCards.size} ô) — chiến ngay nhà #$attempt!",
                    GameScreenState.BATTLE_SCOUT,
                )
                return quickLoot
            }

            // Instant zero-extra-capture loot check when pre-parsed from scout frame; fallback OCR only if missing!
            val loot = scoutAnalysis.preParsedLoot?.takeIf { it.isValid } ?: ctx.withFrame { frame ->
                val primary = ctx.screenDetector.readEnemyLoot(frame, latestCal)
                if (primary.isValid) {
                    primary
                } else {
                    val fallbackOcr = ctx.ocrEngine.recognizeRoi(
                        frame = frame,
                        roi = com.cocauto.helper.model.NormRect(0.01f, 0.095f, 0.28f, 0.36f),
                        enhance = true,
                    )
                    ResourceParser.parseEnemyLootLines(fallbackOcr.lines)
                }
            } ?: LootReading()

            BotStateStore.updateStats { it.copy(lastScannedLoot = loot) }
            BotStateStore.setAction(
                "Nhà #$attempt: V=${formatK(loot.gold)} D=${formatK(loot.elixir)} DE=${loot.darkElixir}",
                GameScreenState.BATTLE_SCOUT,
            )
            BotStateStore.log(
                "Soi nhà #$attempt: Vàng ${formatK(loot.gold)} | Dầu ${formatK(loot.elixir)} | DE ${loot.darkElixir}",
                LogLevel.INFO,
            )

            val matched = ResourceParser.matchesLootFilter(loot, effectiveCfg)
            if (matched) {
                return loot
            }

            if (attempt == maxNexts) {
                return if (effectiveCfg.attackWhenMaxNextReached) {
                    BotStateStore.log("Đạt giới hạn $maxNexts lượt Next — tự động đánh luôn nhà hiện tại.", LogLevel.WARN)
                    loot
                } else {
                    BotStateStore.log("Đạt $maxNexts lượt Next không đạt ngưỡng — quay về nhà chính.", LogLevel.INFO)
                    tapDynamicEndBattleButton(ctx)
                    ctx.sleep(900L)
                    null
                }
            }

            BotStateStore.updateStats { it.copy(basesSkipped = it.basesSkipped + 1) }
            val nextTap = scoutAnalysis.suggestedTapPoint ?: latestCal.nextBaseButton
            ctx.tap(nextTap, delayAfter = false)
            ctx.sleep(550L)
        }
        return null
    }

    private suspend fun waitUntilScoutReady(
        ctx: BotExecutionContext,
        timeoutMs: Long,
    ): com.cocauto.helper.vision.ScreenAnalysis? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            ctx.ensureRunning()
            val analysis = ctx.withFrame { frame ->
                ctx.screenDetector.analyzeScreen(frame, ctx.calibration, BotStateStore.runtime.value.foregroundPackage)
            }
            when (analysis?.state) {
                GameScreenState.BATTLE_SCOUT, GameScreenState.BATTLE_ACTIVE -> return analysis
                GameScreenState.HOME_VILLAGE -> return null
                GameScreenState.DISCONNECTED_DIALOG -> {
                    analysis.suggestedTapPoint?.let { ctx.tap(it, delayAfter = false) }
                    return null
                }
                else -> ctx.sleep(260L)
            }
        }
        return null
    }

    private suspend fun monitorAndFinishBattle(
        ctx: BotExecutionContext,
        targetLoot: LootReading,
        cfg: com.cocauto.helper.model.HomeFarmConfig = ctx.config.homeFarm,
    ) {
        val cal = ctx.calibration
        val startMs = System.currentTimeMillis()
        val maxDurationMs = cfg.maxBattleDurationSec.coerceIn(20, 210) * 1_000L
        var emptyTroopsSinceMs: Long? = null

        while (System.currentTimeMillis() - startMs < maxDurationMs) {
            ctx.ensureRunning()
            val elapsedSec = ((System.currentTimeMillis() - startMs) / 1000L).toInt()
            BotStateStore.setAction("Đang theo dõi trận đánh (${elapsedSec}s/${cfg.maxBattleDurationSec}s)", GameScreenState.BATTLE_ACTIVE)

            val analysis = ctx.withFrame { frame ->
                ctx.screenDetector.analyzeScreen(frame, cal, BotStateStore.runtime.value.foregroundPackage)
            }

            when (analysis?.state) {
                GameScreenState.BATTLE_SUMMARY -> {
                    val summaryLoot = ResourceParser.parseBattleSummaryLoot(analysis.fullLines)
                    val earnedLoot = if (summaryLoot.isValid) summaryLoot else targetLoot
                    BotStateStore.setAction("Đánh xong — quay về làng ngay!", GameScreenState.BATTLE_SUMMARY)
                    BotStateStore.log(
                        "Trận đánh kết thúc (+${formatK(earnedLoot.gold)} Vàng, +${formatK(earnedLoot.elixir)} Dầu) — bấm Về làng ngay!",
                        LogLevel.SUCCESS,
                    )
                    recordAttackSuccess(earnedLoot)
                    returnHomeAndConfirmVillage(ctx, analysis.suggestedTapPoint ?: cal.returnHomeButton)
                    return
                }

                GameScreenState.HOME_VILLAGE -> {
                    recordAttackSuccess(targetLoot)
                    return
                }

                GameScreenState.POPUP_DIALOG -> {
                    // Reward chest / Star bonus popped up immediately at end of battle
                    ctx.tap(analysis.suggestedTapPoint ?: NormPoint(0.50f, 0.88f), delayAfter = false)
                    ctx.sleep(450L)
                }

                GameScreenState.DISCONNECTED_DIALOG -> {
                    analysis.suggestedTapPoint?.let { ctx.tap(it, delayAfter = false) }
                    ctx.sleep(2_500L)
                    return
                }

                else -> {
                    // Auto-pick mid-battle seasonal event card ("CHỌN MỘT PHẦN THƯỞNG!" / "PICK A REWARD!") immediately
                    val hasEventCardPicker = analysis?.fullLines?.any { line ->
                        val n = ResourceParser.normalizeForMatch(line.text)
                        line.bounds.centerY < 0.28f &&
                            (n.contains("chon mot phan thuong") || n.contains("pick a reward") || n.contains("choose a reward"))
                    } == true
                    if (hasEventCardPicker) {
                        ctx.tap(NormPoint(0.34f, 0.52f), delayAfter = false)
                        ctx.sleep(450L)
                        continue
                    }

                    // Optional early surrender once all troop slots turned grayscale
                    if (cfg.earlySurrenderWhenTroopsEmpty && elapsedSec >= 8) {
                        val allEmpty = DeployStrategyEngine.areAllTroopSlotsEmpty(ctx)
                        if (allEmpty) {
                            val firstEmpty = emptyTroopsSinceMs ?: System.currentTimeMillis().also { emptyTroopsSinceMs = it }
                            if (System.currentTimeMillis() - firstEmpty >= cfg.earlySurrenderWaitSec * 1_000L) {
                                BotStateStore.log("Đã hết quân sau ${cfg.earlySurrenderWaitSec}s — kết thúc sớm đánh trận mới.", LogLevel.INFO)
                                triggerSurrenderAndReturn(ctx)
                                recordAttackSuccess(targetLoot)
                                return
                            }
                        } else {
                            emptyTroopsSinceMs = null
                        }
                    }
                    // In OLED Black Screen mode, poll slightly calmer so panel stays pure black >90% of battle!
                    val pollDelayMs = if (com.cocauto.helper.overlay.BlackScreenOverlayManager.isActive) 1_650L else 700L
                    ctx.sleep(pollDelayMs)
                }
            }
        }

        // Max battle time reached — surrender cleanly and return home
        BotStateStore.log("Đạt thời gian tối đa trận (${cfg.maxBattleDurationSec}s) — quay về nhà chính.", LogLevel.INFO)
        triggerSurrenderAndReturn(ctx)
        recordAttackSuccess(targetLoot)
    }

    private suspend fun tapDynamicEndBattleButton(ctx: BotExecutionContext) {
        val dynamicEndTap = ctx.withFrame { frame ->
            val endOcr = ctx.ocrEngine.recognizeRoi(
                frame,
                com.cocauto.helper.model.NormRect(0.02f, 0.56f, 0.28f, 0.84f),
                enhance = true,
            )
            endOcr.lines.firstOrNull { ResourceParser.isEndBattleText(it.text) }?.center
        } ?: NormPoint(0.102f, 0.695f)
        ctx.tap(dynamicEndTap, delayAfter = false)
    }

    private suspend fun triggerSurrenderAndReturn(ctx: BotExecutionContext) {
        val cal = ctx.calibration
        // Dynamically locate "Kết thúc Trận chiến" / "Đầu hàng" / "End Battle" via OCR so notch/aspect shifts NEVER miss!
        tapDynamicEndBattleButton(ctx)
        ctx.sleep(550L)

        // Dynamically locate "Okay" / "Đồng ý" / "OK" button in surrender confirmation dialog via OCR
        val confirmTap = ctx.withFrame { frame ->
            val dialogOcr = ctx.ocrEngine.recognizeRoi(frame, cal.dialogCenterRoi, enhance = true)
            dialogOcr.lines.firstOrNull { ResourceParser.isConfirmDialogButtonText(it.text) }?.center
        } ?: cal.surrenderConfirmButton

        ctx.tap(confirmTap, delayAfter = false)
        ctx.sleep(900L)

        val returnTap = ctx.withFrame { frame ->
            val sumOcr = ctx.ocrEngine.recognizeRoi(frame, cal.returnHomeRoi, enhance = true)
            sumOcr.lines.firstOrNull { ResourceParser.isReturnHomeText(it.text) }?.center
        } ?: cal.returnHomeButton

        returnHomeAndConfirmVillage(ctx, returnTap)
    }

    /**
     * Taps "Về làng" ("Return Home") immediately, retries if the summary screen is still animating,
     * auto-dismisses any post-battle Star Bonus / Treasure Chest ("Tiếp tục" / "OK") popup,
     * and returns the instant Home Village is ready so the next farm cycle starts right away!
     */
    private suspend fun returnHomeAndConfirmVillage(
        ctx: BotExecutionContext,
        initialReturnPoint: NormPoint,
    ) {
        val cal = ctx.calibration
        ctx.tap(initialReturnPoint, delayAfter = false)
        ctx.sleep(650L)

        val deadline = System.currentTimeMillis() + 9_000L
        while (System.currentTimeMillis() < deadline) {
            ctx.ensureRunning()
            val analysis = ctx.withFrame { frame ->
                ctx.screenDetector.analyzeScreen(frame, cal, BotStateStore.runtime.value.foregroundPackage)
            }
            when (analysis?.state) {
                GameScreenState.HOME_VILLAGE -> {
                    BotStateStore.setAction("Đã về làng — chạy lệnh tiếp theo!", GameScreenState.HOME_VILLAGE)
                    return
                }

                GameScreenState.BATTLE_SUMMARY -> {
                    // Summary button hadn't finished fade-in on previous tap -> tap "Về làng" again immediately
                    ctx.tap(analysis.suggestedTapPoint ?: cal.returnHomeButton, delayAfter = false)
                    ctx.sleep(600L)
                }

                GameScreenState.POPUP_DIALOG -> {
                    // Dismiss Star Bonus / Chest Reward ("Tiếp tục" / "OK") immediately
                    BotStateStore.setAction("Đóng phần thưởng sau trận...", GameScreenState.POPUP_DIALOG)
                    ctx.tap(analysis.suggestedTapPoint ?: NormPoint(0.50f, 0.88f), delayAfter = false)
                    ctx.sleep(500L)
                }

                GameScreenState.LOADING -> {
                    ctx.sleep(400L)
                }

                else -> {
                    ctx.sleep(450L)
                }
            }
        }
    }

    private fun recordAttackSuccess(targetLoot: LootReading) {
        BotStateStore.updateStats { s ->
            s.copy(
                attacksCompleted = s.attacksCompleted + 1,
                estimatedGoldLooted = s.estimatedGoldLooted + targetLoot.gold,
                estimatedElixirLooted = s.estimatedElixirLooted + targetLoot.elixir,
                estimatedDarkElixirLooted = s.estimatedDarkElixirLooted + targetLoot.darkElixir,
            )
        }
    }

    private fun formatK(value: Long): String = when {
        value >= 1_000_000L -> String.format("%.2fM", value / 1_000_000.0)
        value >= 1_000L -> "${value / 1_000L}K"
        else -> value.toString()
    }
}
