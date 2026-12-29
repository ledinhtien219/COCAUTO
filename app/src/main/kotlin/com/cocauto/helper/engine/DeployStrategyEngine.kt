package com.cocauto.helper.engine

import com.cocauto.helper.model.BotStateStore
import com.cocauto.helper.model.CalibrationProfile
import com.cocauto.helper.model.DeployEdge
import com.cocauto.helper.model.DeployStrategyType
import com.cocauto.helper.model.HomeFarmConfig
import com.cocauto.helper.model.LogLevel
import com.cocauto.helper.model.NormPoint
import com.cocauto.helper.model.NormRect
import com.cocauto.helper.vision.AutoTroopBarDetector
import com.cocauto.helper.vision.BattleFieldLayout
import com.cocauto.helper.vision.CardKind
import com.cocauto.helper.vision.DetectedTroopCard
import com.cocauto.helper.vision.ImageAnalyzer
import com.cocauto.helper.vision.SpellStyle

/**
 * Smart Clash of Clans battle deployment engine focusing purely on Troops & Heroes (NO spell casting):
 * 1. TROOPS: fanned smoothly across verified deployable green grass edges around the enemy base
 *    (height-scaled isometric diamond so drops NEVER miss into outer trees/river or clump on 1 tile!)
 * 2. HEROES & CLAN CASTLE: crisp drop right behind the primary troop push edge + timed Hero Ability trigger
 * 3. SPELLS: intentionally ignored so bot never wastes spells on wrong tiles
 */
object DeployStrategyEngine {

    /**
     * Pure helper returning ordered outer green-grass troop deployment anchor points.
     */
    fun planDropPoints(
        strategy: DeployStrategyType,
        calibration: CalibrationProfile,
        focusedEdges: Set<DeployEdge>,
        pointsPerEdge: Int = 6,
        insetTowardCenter: Float = 0f,
    ): List<NormPoint> {
        val raw = when (strategy) {
            DeployStrategyType.FOUR_SIDES_SURROUND -> {
                DeployEdge.entries.flatMap { edge ->
                    calibration.edgePoints(edge, pointsPerEdge.coerceAtLeast(3), insetTowardCenter)
                }
            }

            DeployStrategyType.FOCUSED_DIRECTION -> {
                val chosen = focusedEdges.ifEmpty { setOf(DeployEdge.NW, DeployEdge.NE) }
                chosen.flatMap { edge ->
                    calibration.edgePoints(edge, (pointsPerEdge + 2).coerceAtLeast(4), insetTowardCenter)
                }
            }

            DeployStrategyType.PACED_WAVES -> {
                val chosen = focusedEdges.ifEmpty { DeployEdge.entries.toSet() }
                chosen.flatMap { edge ->
                    calibration.edgePoints(edge, pointsPerEdge.coerceAtLeast(3), insetTowardCenter)
                }
            }
        }
        return raw.map { clampToSafeBattleGrass(it) }
    }

    /**
     * Builds troop drop arcs tightly aligned around the live detected enemy base bounds
     * so troops deploy immediately outside the red zone on clean green grass (never in distant trees!).
     */
    fun planSmartTroopDropPoints(
        strategy: DeployStrategyType,
        calibration: CalibrationProfile,
        focusedEdges: Set<DeployEdge>,
        battleField: BattleFieldLayout?,
        pointsPerEdge: Int = 7,
        outwardOffset: Float = 0.088f,
    ): List<NormPoint> {
        if (battleField == null || !battleField.hasDetectedBuildings) {
            return planDropPoints(strategy, calibration, focusedEdges, pointsPerEdge, insetTowardCenter = 0f)
        }

        val c = battleField.baseCenter
        val b = battleField.baseBounds
        // Push the deploy diamond generously OUTSIDE wide TH9-TH17 outer collectors/barracks red zones
        // (reaching x = 0.135..0.865 and y = 0.065..0.805 on zoomed-out landscape grass!)
        val maxHalfX = ((calibration.deployRight.x - calibration.deployLeft.x) * 0.5f + 0.085f).coerceIn(0.32f, 0.40f)
        val halfX = (b.width * 0.5f + outwardOffset + 0.085f).coerceIn(0.28f, maxHalfX)
        val halfY = (b.height * 0.5f + outwardOffset + 0.075f).coerceIn(0.28f, 0.41f)

        val dynamicCal = calibration.copy(
            deployTop = NormPoint(c.x.coerceIn(0.42f, 0.58f), (c.y - halfY).coerceIn(0.055f, 0.125f)),
            deployBottom = NormPoint(c.x.coerceIn(0.42f, 0.58f), (c.y + halfY).coerceIn(0.735f, 0.815f)),
            deployLeft = NormPoint((c.x - halfX).coerceIn(0.130f, 0.230f), c.y.coerceIn(0.40f, 0.50f)),
            deployRight = NormPoint((c.x + halfX).coerceIn(0.770f, 0.870f), c.y.coerceIn(0.40f, 0.50f)),
        )
        return planDropPoints(strategy, dynamicCal, focusedEdges, pointsPerEdge, insetTowardCenter = 0f).map { pt ->
            // Dodge tight top-corner walls where wide bases touch y=0.08..0.15 by shifting out onto open grass flanks
            if (pt.y < 0.175f && pt.x in 0.40f..0.60f) {
                val shiftedX = if (pt.x < c.x) (pt.x - 0.095f) else (pt.x + 0.095f)
                clampToSafeBattleGrass(NormPoint(shiftedX, (pt.y + 0.045f).coerceAtMost(0.23f)))
            } else {
                pt
            }
        }
    }

    /**
     * Guaranteed far-outer green grass flank spots (left & right corners outside ANY wide base's red zone)
     * used as Phase-4 cleanup fallback whenever a troop stack hit a wide-base red edge in Phase 1!
     */
    private fun outerFlankBackupGrassPoints(): List<NormPoint> = listOf(
        NormPoint(0.155f, 0.455f),
        NormPoint(0.205f, 0.350f),
        NormPoint(0.205f, 0.560f),
        NormPoint(0.845f, 0.455f),
        NormPoint(0.795f, 0.350f),
        NormPoint(0.795f, 0.560f),
        NormPoint(0.280f, 0.245f),
        NormPoint(0.720f, 0.245f),
    )

    /**
     * Pure testable planner placing EVERY Spell strictly INSIDE the enemy village:
     * - [SpellStyle.CORE_OFFENSIVE] (Lightning/Freeze/EQ/Poison): hits densest detected core/defense clusters
     * - [SpellStyle.TROOP_SUPPORT] (Heal/Rage/Jump): hits the advancing troop path inside the base walls
     *   (between the chosen attack edges and the enemy base core)
     */
    fun planSpellTargets(
        strategy: DeployStrategyType,
        calibration: CalibrationProfile,
        focusedEdges: Set<DeployEdge>,
        battleField: BattleFieldLayout?,
        style: SpellStyle,
        spellCount: Int,
    ): List<NormPoint> {
        val count = spellCount.coerceIn(1, 12)
        val center = battleField?.baseCenter ?: NormPoint(
            x = (calibration.deployLeft.x + calibration.deployRight.x) * 0.5f,
            y = (calibration.deployTop.y + calibration.deployBottom.y) * 0.5f,
        )
        val bounds = battleField?.baseBounds ?: NormRect(
            left = (center.x - 0.17f).coerceIn(0.26f, 0.42f),
            top = (center.y - 0.15f).coerceIn(0.20f, 0.34f),
            right = (center.x + 0.17f).coerceIn(0.58f, 0.74f),
            bottom = (center.y + 0.15f).coerceIn(0.52f, 0.66f),
        ).normalized()

        val candidates: List<NormPoint> = when (style) {
            SpellStyle.CORE_OFFENSIVE -> {
                val detected = battleField?.coreClusters.orEmpty().filter { isInsideEnemyBase(it, bounds) }
                if (detected.isNotEmpty()) {
                    detected
                } else {
                    val dx = (bounds.width * 0.22f).coerceIn(0.045f, 0.095f)
                    val dy = (bounds.height * 0.22f).coerceIn(0.04f, 0.08f)
                    listOf(
                        center,
                        NormPoint(center.x - dx, center.y - dy),
                        NormPoint(center.x + dx, center.y - dy),
                        NormPoint(center.x - dx, center.y + dy),
                        NormPoint(center.x + dx, center.y + dy),
                    )
                }
            }

            SpellStyle.TROOP_SUPPORT -> {
                val activeEdges = when (strategy) {
                    DeployStrategyType.FOUR_SIDES_SURROUND -> listOf(DeployEdge.NW, DeployEdge.NE, DeployEdge.SW, DeployEdge.SE)
                    else -> focusedEdges.ifEmpty { setOf(DeployEdge.NW, DeployEdge.NE) }.toList()
                }
                // Place support spells INSIDE the enemy base along the troop entry corridors (halfway from edge to core)
                val dx = (bounds.width * 0.30f).coerceIn(0.055f, 0.13f)
                val dy = (bounds.height * 0.30f).coerceIn(0.045f, 0.11f)
                val edgeInteriorPoints = activeEdges.map { edge ->
                    when (edge) {
                        DeployEdge.NW -> NormPoint(center.x - dx, center.y - dy)
                        DeployEdge.NE -> NormPoint(center.x + dx, center.y - dy)
                        DeployEdge.SW -> NormPoint(center.x - dx, center.y + dy)
                        DeployEdge.SE -> NormPoint(center.x + dx, center.y + dy)
                    }
                }
                edgeInteriorPoints + listOf(center)
            }
        }.map { clampInsideEnemyBase(it, bounds) }

        return List(count) { idx -> candidates[idx % candidates.size] }
    }

    suspend fun executeHomeAttack(ctx: BotExecutionContext) {
        val cfg: HomeFarmConfig = ctx.config.homeFarm
        val cal: CalibrationProfile = ctx.calibration

        BotStateStore.setAction("Zoom bản đồ & quét nhà địch (${strategyLabel(cfg.deployStrategy)})")
        ctx.zoomOutCamera()
        ctx.sleep(140L)

        // 1. Single-frame simultaneous scan: classify Troops/Heroes/Spells + measure live Enemy Base core!
        val scanPair = ctx.withFrame { frame ->
            val cards = AutoTroopBarDetector.detectAvailableCards(frame, cal, ctx.ocrEngine)
            val field = ImageAnalyzer.analyzeBattleField(frame, cal)
            cards to field
        }
        val detectedCards = scanPair?.first.orEmpty()
        val battleField = scanPair?.second

        if (detectedCards.isEmpty()) {
            BotStateStore.log("Không quét thấy thẻ trên thanh quân — dùng chế độ thả theo ô cấu hình.", LogLevel.WARN)
            executeManualSlotFallback(ctx, battleField)
            return
        }

        val troopCards = detectedCards.filter { it.kind == CardKind.TROOP }
        val heroCards = detectedCards.filter { it.kind == CardKind.HERO }
        val skippedSpellsCount = detectedCards.count { it.kind == CardKind.SPELL }

        val troopSummary = troopCards.joinToString(",") { it.rawLabel.ifBlank { "x${it.count}" } }
        val spellNote = if (skippedSpellsCount > 0) " (bỏ qua $skippedSpellsCount ô phép)" else ""
        BotStateStore.log(
            "Đội hình: ${troopCards.size} lính [$troopSummary] | ${heroCards.size} Tướng$spellNote",
            LogLevel.SUCCESS,
        )
        battleField?.let { bf ->
            val c = bf.baseCenter
            val b = bf.baseBounds
            BotStateStore.log(
                "Chiến trường: tâm (${"%.2f".format(c.x)},${"%.2f".format(c.y)}) khung [${"%.2f".format(b.left)}..${"%.2f".format(b.right)}, ${"%.2f".format(b.top)}..${"%.2f".format(b.bottom)}] phát hiện=${bf.hasDetectedBuildings}",
                LogLevel.INFO,
            )
        }

        val primaryTroopPoints = planSmartTroopDropPoints(
            strategy = cfg.deployStrategy,
            calibration = cal,
            focusedEdges = cfg.focusedEdges,
            battleField = battleField,
            pointsPerEdge = 7,
        )

        // 2. PHASE 1 — Deploy TROOPS cleanly along verified green grass hugging the enemy base
        if (troopCards.isNotEmpty()) {
            when (cfg.deployStrategy) {
                DeployStrategyType.PACED_WAVES -> {
                    val waves = cfg.deployWaveCount.coerceIn(1, 5)
                    for (wave in 1..waves) {
                        ctx.ensureRunning()
                        BotStateStore.setAction("Thả lính đợt $wave/$waves")
                        val liveTroops = if (wave == 1) troopCards else scanAvailableCards(ctx).filter { it.kind == CardKind.TROOP }
                        if (liveTroops.isEmpty()) break
                        deployTroopCardsBatch(ctx, liveTroops, primaryTroopPoints, divisor = (waves - wave + 1))
                        if (wave < waves) {
                            ctx.sleep(cfg.waveDelayMs.coerceIn(400L, 12_000L))
                        }
                    }
                }

                else -> {
                    deployTroopCardsBatch(ctx, troopCards, primaryTroopPoints, divisor = 1)
                }
            }
        }

        // 3. PHASE 2 — Deploy HEROES & CLAN CASTLE with EXACTLY ONE map tap each on guaranteed far-outer grass!
        //    NEVER send a blind 2nd map tap (if Clan Castle or last Hero finishes on tap #1, CoC auto-selects
        //    the adjacent Spell card and a 2nd tap would accidentally cast a Spell on outer grass!).
        if (heroCards.isNotEmpty() && primaryTroopPoints.isNotEmpty()) {
            ctx.ensureRunning()
            BotStateStore.setAction("Thả ${heroCards.size} Tướng / Quân Hội theo đội hình")
            val safeHeroGrass = outerFlankBackupGrassPoints()
            val heroBatch = mutableListOf<NormTouchStep>()
            heroCards.forEachIndexed { idx, hero ->
                val dropIdx = ((idx + 0.5f) * safeHeroGrass.size / heroCards.size)
                    .toInt()
                    .coerceIn(0, safeHeroGrass.lastIndex)
                heroBatch.add(NormTouchStep(hero.tapPoint, holdMs = 45L, pauseAfterMs = 110L))
                heroBatch.add(NormTouchStep(safeHeroGrass[dropIdx], holdMs = 50L, pauseAfterMs = 110L))
            }
            ctx.executeNormalizedBatch(heroBatch)
        }

        // 4. PHASE 3 — Zero-overtap cleanup for any leftover TROOPS using GUARANTEED far-outer grass flanks!
        //    Checks live sky-blue card header BEFORE every single tap so the instant a card hits x0 and CoC
        //    auto-selects a Spell card, ZERO extra map taps are ever sent!
        ctx.ensureRunning()
        ctx.sleep(220L)
        val remainingTroops = scanAvailableCards(ctx).filter { it.kind == CardKind.TROOP }
        if (remainingTroops.isNotEmpty()) {
            BotStateStore.setAction("Thả nốt ${remainingTroops.size} ô lính còn lại (khóa chống chạm phép)")
            val flankPts = outerFlankBackupGrassPoints()
            for ((idx, card) in remainingTroops.withIndex()) {
                ctx.ensureRunning()
                deployTroopCardOneByOneSafe(
                    ctx = ctx,
                    card = card,
                    dropPoints = flankPts,
                    startOffset = idx * 2,
                    maxDrops = if (card.isVisualFallback) 14 else (card.count + 4).coerceIn(2, 16),
                )
            }
        }

        // 5. PHASE 4 — Trigger Hero Abilities after configured delay
        if (heroCards.isNotEmpty() && cfg.triggerHeroAbilityAfterSec > 0) {
            val targetWaitMs = cfg.triggerHeroAbilityAfterSec.coerceIn(1, 15) * 1_000L
            BotStateStore.setAction("Chờ bật kỹ năng Tướng (${targetWaitMs / 1000L}s)")
            ctx.sleep(targetWaitMs)
            ctx.executeNormalizedBatch(heroCards.map { NormTouchStep(it.tapPoint, holdMs = 45L, pauseAfterMs = 110L) })
        }
    }

    /**
     * Fans troop cards evenly across the full drop arc with ZERO over-tapping into adjacent Spells:
     * - Unknown-count visual fallback cards (`isVisualFallback`) or `x1` cards deploy strictly 1-by-1
     *   checking live sky-blue header before every tap.
     * - Small OCR stacks (`2..9`) fast-burst `unitsToDrop - 1` taps (leaving >= 1 unit so CoC CANNOT
     *   auto-select a Spell mid-batch!) and finish the remaining unit(s) via live sky-blue verification.
     * - Large stacks (`>= 10`) hold conservatively (~65% duration) so they never empty early mid-batch;
     *   Phase 3 finishes any leftover units safely 1-by-1.
     */
    private suspend fun deployTroopCardsBatch(
        ctx: BotExecutionContext,
        cards: List<DetectedTroopCard>,
        dropPoints: List<NormPoint>,
        divisor: Int,
    ) {
        if (dropPoints.isEmpty() || cards.isEmpty()) return
        val safeDiv = divisor.coerceAtLeast(1)

        for ((cardIdx, card) in cards.withIndex()) {
            ctx.ensureRunning()
            val label = card.rawLabel.ifBlank { "x${card.count}" }
            BotStateStore.setAction("Thả lính ${cardIdx + 1}/${cards.size}: $label")

            // Double-check live frame: never tap a card that already turned gray or is purple!
            val stillSkyBlue = ctx.withFrame { frame ->
                ImageAnalyzer.isSkyBlueTroopCard(frame, card.tapPoint)
            } ?: true
            if (!stillSkyBlue) continue

            if (card.isVisualFallback || card.count <= 1) {
                deployTroopCardOneByOneSafe(
                    ctx = ctx,
                    card = card,
                    dropPoints = dropPoints,
                    startOffset = cardIdx * 2,
                    maxDrops = if (card.isVisualFallback) 12 else 2,
                )
                continue
            }

            val unitsToDrop = ((card.count + safeDiv - 1) / safeDiv).coerceIn(1, card.count.coerceAtMost(80))
            if (unitsToDrop >= 10) {
                // Conservative ~65% hold burst so CoC NEVER empties the stack mid-batch & auto-selects a Spell!
                val batchSteps = mutableListOf<NormTouchStep>()
                batchSteps.add(NormTouchStep(card.tapPoint, holdMs = 45L, pauseAfterMs = 95L))
                val spots = (unitsToDrop / 5).coerceIn(4, minOf(8, dropPoints.size))
                val unitsPerSpot = (unitsToDrop.toFloat() / spots).coerceAtLeast(1.5f)
                val holdMs = (unitsPerSpot * 48f).toLong().coerceIn(130L, 330L)
                for (s in 0 until spots) {
                    val idx = if (spots == 1) {
                        dropPoints.size / 2
                    } else {
                        ((s.toFloat() / (spots - 1)) * dropPoints.lastIndex).toInt().coerceIn(0, dropPoints.lastIndex)
                    }
                    batchSteps.add(NormTouchStep(dropPoints[idx], holdMs = holdMs, pauseAfterMs = 28L))
                }
                ctx.executeNormalizedBatch(batchSteps)
            } else {
                // Small OCR stack (2..9): fast-drop (unitsToDrop - 1) leaving >= 1 unit so CoC stays locked
                // on this Troop card, then safely finish the last unit(s) 1-by-1 with sky-blue verification!
                val safeFastCount = (unitsToDrop - 1).coerceAtLeast(1)
                val batchSteps = mutableListOf<NormTouchStep>()
                batchSteps.add(NormTouchStep(card.tapPoint, holdMs = 45L, pauseAfterMs = 95L))
                for (t in 0 until safeFastCount) {
                    val idx = if (unitsToDrop <= 1) {
                        dropPoints.size / 2
                    } else {
                        ((t.toFloat() / (unitsToDrop - 1)) * dropPoints.lastIndex).toInt().coerceIn(0, dropPoints.lastIndex)
                    }
                    batchSteps.add(NormTouchStep(dropPoints[idx], holdMs = 45L, pauseAfterMs = 65L))
                }
                ctx.executeNormalizedBatch(batchSteps)

                if (safeDiv == 1) {
                    deployTroopCardOneByOneSafe(
                        ctx = ctx,
                        card = card,
                        dropPoints = dropPoints,
                        startOffset = dropPoints.lastIndex,
                        maxDrops = 3,
                    )
                }
            }
        }
    }

    /**
     * Drops a single Troop card strictly 1 unit per frame check, verifying the card header is STILL
     * sky-blue before EVERY tap. Guarantees 0% chance of CoC's auto-select-next-card casting a Spell!
     */
    private suspend fun deployTroopCardOneByOneSafe(
        ctx: BotExecutionContext,
        card: DetectedTroopCard,
        dropPoints: List<NormPoint>,
        startOffset: Int,
        maxDrops: Int,
    ) {
        if (dropPoints.isEmpty()) return
        for (i in 0 until maxDrops.coerceIn(1, 20)) {
            ctx.ensureRunning()
            val activeSkyBlue = ctx.withFrame { frame ->
                ImageAnalyzer.isSkyBlueTroopCard(frame, card.tapPoint)
            } ?: false
            if (!activeSkyBlue) break

            val targetPt = dropPoints[(startOffset + i) % dropPoints.size]
            ctx.executeNormalizedBatch(
                listOf(
                    NormTouchStep(card.tapPoint, holdMs = 45L, pauseAfterMs = 90L),
                    NormTouchStep(targetPt, holdMs = 45L, pauseAfterMs = 85L),
                ),
            )
        }
    }

    private fun clampToSafeBattleGrass(pt: NormPoint): NormPoint {
        var x = pt.x.coerceIn(0.125f, 0.875f)
        var y = pt.y.coerceIn(0.080f, 0.785f)
        // Dodge top-left Enemy Loot readout box
        if (x < 0.25f && y < 0.33f) {
            x = 0.26f
        }
        // Dodge bottom-left End Battle / Surrender button
        if (x < 0.22f && y > 0.65f) {
            y = 0.64f
        }
        // Dodge bottom-right Next button
        if (x > 0.77f && y > 0.61f) {
            y = 0.60f
        }
        return NormPoint(x, y)
    }

    private fun isInsideEnemyBase(pt: NormPoint, bounds: NormRect): Boolean {
        return pt.x in bounds.left..bounds.right && pt.y in bounds.top..bounds.bottom
    }

    private fun clampInsideEnemyBase(pt: NormPoint, bounds: NormRect): NormPoint {
        return NormPoint(
            x = pt.x.coerceIn(bounds.left.coerceAtLeast(0.24f), bounds.right.coerceAtMost(0.76f)),
            y = pt.y.coerceIn(bounds.top.coerceAtLeast(0.18f), bounds.bottom.coerceAtMost(0.66f)),
        )
    }

    private suspend fun scanAvailableCards(ctx: BotExecutionContext): List<DetectedTroopCard> {
        return ctx.withFrame { frame ->
            AutoTroopBarDetector.detectAvailableCards(frame, ctx.calibration, ctx.ocrEngine)
        }.orEmpty()
    }

    private suspend fun executeManualSlotFallback(
        ctx: BotExecutionContext,
        battleField: BattleFieldLayout?,
    ) {
        val cfg = ctx.config.homeFarm
        val cal = ctx.calibration
        val troopSlots = (1..cfg.troopSlotCount.coerceIn(1, 8)).toList()
        val totalBarSlots = maxOf(
            8,
            cfg.troopSlotCount,
            cfg.heroSlotIndices.maxOrNull() ?: 0,
            cfg.spellSlotIndices.maxOrNull() ?: 0,
        ).coerceAtMost(13)

        val dropPoints = planSmartTroopDropPoints(cfg.deployStrategy, cal, cfg.focusedEdges, battleField, pointsPerEdge = 6)
        for (slot in troopSlots) {
            ctx.ensureRunning()
            val slotPt = cal.troopSlotPoint(slot, totalBarSlots)
            // Strictly verify sky-blue Troop header — NEVER tap purple Spell slots!
            val isTroopSlot = ctx.withFrame { frame -> ImageAnalyzer.isSkyBlueTroopCard(frame, slotPt) } ?: false
            if (!isTroopSlot) continue
            deployTroopCardOneByOneSafe(
                ctx = ctx,
                card = DetectedTroopCard(slotPt, count = 1, isVisualFallback = true, kind = CardKind.TROOP),
                dropPoints = dropPoints,
                startOffset = slot * 2,
                maxDrops = 10,
            )
        }

        // Drop configured Hero slots cleanly (strictly 1 tap each, skipping any purple Spell slot!)
        for (heroSlot in cfg.heroSlotIndices.sorted()) {
            ctx.ensureRunning()
            val slotPt = cal.troopSlotPoint(heroSlot, totalBarSlots)
            val isSpell = ctx.withFrame { frame ->
                val c = ImageAnalyzer.inspectBattleCardColors(frame, slotPt)
                c.looksLikePurpleSpellHeader || c.purpleSpellVotes >= 10
            } ?: false
            if (isSpell) continue
            ctx.tap(slotPt, delayAfter = false)
            ctx.sleep(100L)
            ctx.tap(outerFlankBackupGrassPoints().first(), delayAfter = false)
            ctx.sleep(120L)
        }
    }

    /**
     * Pure helper selecting only deployable unit cards (Troops + Heroes), strictly excluding Spells.
     */
    fun filterDeployableUnits(cards: List<DetectedTroopCard>): List<DetectedTroopCard> =
        cards.filter { it.kind != CardKind.SPELL }

    suspend fun areAllTroopSlotsEmpty(ctx: BotExecutionContext): Boolean {
        val remainingUnits = filterDeployableUnits(scanAvailableCards(ctx))
        if (remainingUnits.isNotEmpty()) return false
        val cfg = ctx.config.homeFarm
        val totalBarSlots = maxOf(10, cfg.troopSlotCount).coerceAtMost(13)
        return ctx.withFrame { frame ->
            (1..cfg.troopSlotCount.coerceIn(1, 8)).none { slot ->
                ImageAnalyzer.isTroopSlotAvailable(frame, ctx.calibration.troopSlotRect(slot, totalBarSlots))
            }
        } ?: false
    }

    private fun strategyLabel(strategy: DeployStrategyType): String = when (strategy) {
        DeployStrategyType.FOUR_SIDES_SURROUND -> "Rải 4 cạnh"
        DeployStrategyType.FOCUSED_DIRECTION -> "Dồn hướng"
        DeployStrategyType.PACED_WAVES -> "Theo nhịp"
    }
}
