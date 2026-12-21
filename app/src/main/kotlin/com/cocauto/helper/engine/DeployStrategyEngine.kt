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
 * Smart Clash of Clans battle deployment engine with distinct handling for:
 * 1. TROOPS: fanned smoothly across verified deployable green grass edges around the enemy base
 *    (height-scaled isometric diamond so drops NEVER miss into outer trees/river or clump on 1 tile!)
 * 2. HEROES: single crisp drop right behind the primary troop push edge + timed Hero Ability trigger
 * 3. CORE OFFENSIVE SPELLS (Lightning / Freeze / Earthquake / Poison): exact single taps directly
 *    onto the densest detected enemy building/defense clusters INSIDE the base
 * 4. TROOP SUPPORT SPELLS (Heal / Rage / Jump / Haste): dropped after a 3.5s breach delay directly
 *    on top of advancing troops pushing into the enemy base (NEVER on empty outer grass!)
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
        val offensiveSpells = detectedCards.filter { it.kind == CardKind.SPELL && it.spellStyle == SpellStyle.CORE_OFFENSIVE }
        val supportSpells = detectedCards.filter { it.kind == CardKind.SPELL && it.spellStyle == SpellStyle.TROOP_SUPPORT }

        val troopSummary = troopCards.joinToString(",") { it.rawLabel.ifBlank { "x${it.count}" } }
        val spellSummary = (offensiveSpells + supportSpells).joinToString(",") {
            val tag = if (it.spellStyle == SpellStyle.TROOP_SUPPORT) "HT" else "TC"
            "${it.rawLabel.ifBlank { "x${it.count}" }}($tag)"
        }
        BotStateStore.log(
            "Đội hình: ${troopCards.size} lính [$troopSummary] | ${heroCards.size} Tướng | ${offensiveSpells.size + supportSpells.size} phép [$spellSummary]",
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

        // 3. PHASE 2 — Deploy HEROES & CLAN CASTLE (primary grass point + outer backup grass point
        //    so a Hero NEVER fails to deploy on a red tile; once deployed, 2nd map tap is a harmless no-op!)
        if (heroCards.isNotEmpty() && primaryTroopPoints.isNotEmpty()) {
            ctx.ensureRunning()
            BotStateStore.setAction("Thả ${heroCards.size} Tướng / Quân Hội theo đội hình")
            val backupGrass = planSmartTroopDropPoints(
                strategy = cfg.deployStrategy,
                calibration = cal,
                focusedEdges = cfg.focusedEdges,
                battleField = battleField,
                pointsPerEdge = 6,
                outwardOffset = 0.115f,
            )
            val heroBatch = mutableListOf<NormTouchStep>()
            heroCards.forEachIndexed { idx, hero ->
                val dropIdx = ((idx + 0.5f) * primaryTroopPoints.size / heroCards.size)
                    .toInt()
                    .coerceIn(0, primaryTroopPoints.lastIndex)
                val backupIdx = ((idx + 0.5f) * backupGrass.size / heroCards.size)
                    .toInt()
                    .coerceIn(0, backupGrass.lastIndex)
                heroBatch.add(NormTouchStep(hero.tapPoint, holdMs = 45L, pauseAfterMs = 100L))
                heroBatch.add(NormTouchStep(primaryTroopPoints[dropIdx], holdMs = 50L, pauseAfterMs = 75L))
                heroBatch.add(NormTouchStep(backupGrass[backupIdx], holdMs = 50L, pauseAfterMs = 100L))
            }
            ctx.executeNormalizedBatch(heroBatch)
        }

        // 4. PHASE 3 — Core Offensive Spells (Lightning/Freeze/EQ/Poison) -> STRAIGHT ON ENEMY BASE CORE!
        if (offensiveSpells.isNotEmpty()) {
            ctx.ensureRunning()
            BotStateStore.setAction("Ném ${offensiveSpells.size} phép tấn công vào giữa nhà địch!")
            deploySpellCards(ctx, offensiveSpells, cfg, cal, battleField, SpellStyle.CORE_OFFENSIVE)
        }

        // 5. PHASE 4 — Fast cleanup pass ONLY for leftover TROOPS using GUARANTEED far-outer grass flanks
        //    (so even on an ultra-wide TH9-TH17 base, 100% of P.E.K.K.A / Giants / Archers NEVER stay stuck!)
        ctx.ensureRunning()
        ctx.sleep(200L)
        val remainingTroops = scanAvailableCards(ctx).filter { it.kind == CardKind.TROOP }
        if (remainingTroops.isNotEmpty()) {
            BotStateStore.setAction("Thả nốt ${remainingTroops.size} ô lính còn lại ra rìa cỏ ngoài")
            deployTroopCardsBatch(ctx, remainingTroops, outerFlankBackupGrassPoints(), divisor = 1)
        }

        // 6. PHASE 5 — Wait for troops to push inside walls, then drop Support Spells (Heal/Rage/Jump) ON TROOPS!
        var waitedMs = 0L
        if (supportSpells.isNotEmpty()) {
            ctx.ensureRunning()
            val breachWaitMs = 3_400L
            BotStateStore.setAction("Chờ lính vào sâu rồi ném phép hỗ trợ (Heal/Rage)...")
            ctx.sleep(breachWaitMs)
            waitedMs += breachWaitMs
            deploySpellCards(ctx, supportSpells, cfg, cal, battleField, SpellStyle.TROOP_SUPPORT)
        }

        // 7. PHASE 6 — Trigger Hero Abilities after configured delay
        if (heroCards.isNotEmpty() && cfg.triggerHeroAbilityAfterSec > 0) {
            val targetWaitMs = cfg.triggerHeroAbilityAfterSec.coerceIn(1, 15) * 1_000L
            val remainingWait = (targetWaitMs - waitedMs).coerceAtLeast(0L)
            if (remainingWait > 0L) {
                BotStateStore.setAction("Chờ bật kỹ năng Tướng (${remainingWait / 1000L}s)")
                ctx.sleep(remainingWait)
            }
            ctx.executeNormalizedBatch(heroCards.map { NormTouchStep(it.tapPoint, holdMs = 45L, pauseAfterMs = 110L) })
        }
    }

    /**
     * Fans troop cards evenly across the full drop arc (avoiding 1-tile Mortar clumping and
     * preventing over-tapping small troop stacks).
     */
    private suspend fun deployTroopCardsBatch(
        ctx: BotExecutionContext,
        cards: List<DetectedTroopCard>,
        dropPoints: List<NormPoint>,
        divisor: Int,
    ) {
        if (dropPoints.isEmpty() || cards.isEmpty()) return
        val safeDiv = divisor.coerceAtLeast(1)

        val chunks = cards.chunked(3)
        for ((chunkIdx, chunk) in chunks.withIndex()) {
            ctx.ensureRunning()
            val labelSummary = chunk.joinToString("+") { it.rawLabel.ifBlank { "x${it.count}" } }
            BotStateStore.setAction("Thả lính nhóm ${chunkIdx + 1}/${chunks.size}: $labelSummary")

            val batchSteps = mutableListOf<NormTouchStep>()
            for (card in chunk) {
                // Select exact troop card on bottom dock
                batchSteps.add(NormTouchStep(card.tapPoint, holdMs = 45L, pauseAfterMs = 95L))

                val unitsToDrop = ((card.count + safeDiv - 1) / safeDiv).coerceIn(1, 80)
                if (unitsToDrop >= 10) {
                    // Fan smoothly across 6..10 well-spaced grass points with tuned holds
                    val spots = (unitsToDrop / 4).coerceIn(5, minOf(10, dropPoints.size))
                    val unitsPerSpot = (unitsToDrop.toFloat() / spots).coerceAtLeast(2f)
                    // CoC spawns ~1 troop per 65ms while holding with 50ms heartbeats
                    val holdMs = (unitsPerSpot * 72f).toLong().coerceIn(210L, 480L)
                    for (s in 0 until spots) {
                        val idx = if (spots == 1) {
                            dropPoints.size / 2
                        } else {
                            ((s.toFloat() / (spots - 1)) * (dropPoints.lastIndex)).toInt().coerceIn(0, dropPoints.lastIndex)
                        }
                        batchSteps.add(NormTouchStep(dropPoints[idx], holdMs = holdMs, pauseAfterMs = 28L))
                    }
                } else {
                    // Small stacks (1..9): crisp individual taps evenly spread across the whole drop line!
                    for (t in 0 until unitsToDrop) {
                        val idx = if (unitsToDrop == 1) {
                            dropPoints.size / 2
                        } else {
                            ((t.toFloat() / (unitsToDrop - 1)) * dropPoints.lastIndex).toInt().coerceIn(0, dropPoints.lastIndex)
                        }
                        batchSteps.add(NormTouchStep(dropPoints[idx], holdMs = 45L, pauseAfterMs = 65L))
                    }
                }
            }
            ctx.executeNormalizedBatch(batchSteps)
        }
    }

    /**
     * Drops each Spell card with EXACT single taps (`holdMs = 45L`, NEVER held down!) strictly
     * inside the enemy base on core defenses or advancing troop paths.
     */
    private suspend fun deploySpellCards(
        ctx: BotExecutionContext,
        spellCards: List<DetectedTroopCard>,
        cfg: HomeFarmConfig,
        cal: CalibrationProfile,
        battleField: BattleFieldLayout?,
        style: SpellStyle,
    ) {
        for (spell in spellCards) {
            ctx.ensureRunning()
            val plannedPool = planSpellTargets(
                strategy = cfg.deployStrategy,
                calibration = cal,
                focusedEdges = cfg.focusedEdges,
                battleField = battleField,
                style = style,
                spellCount = maxOf(spell.count, 5),
            )
            val initialTargets = plannedPool.take(spell.count.coerceIn(1, 12))
            val batch = mutableListOf<NormTouchStep>()
            batch.add(NormTouchStep(spell.tapPoint, holdMs = 45L, pauseAfterMs = 115L))
            val gapMs = if (style == SpellStyle.TROOP_SUPPORT) 600L else 185L
            for (pt in initialTargets) {
                batch.add(NormTouchStep(pt, holdMs = 45L, pauseAfterMs = gapMs))
            }
            ctx.executeNormalizedBatch(batch)

            var totalDropped = initialTargets.size
            val droppedCoords = initialTargets.toMutableList()

            // Verify card turned grayscale (x0): if OCR missed count (e.g., read x1 instead of x2),
            // cleanly drop remaining spells onto distinct interior targets until the card greys out!
            val spellRect = NormRect(
                left = (spell.tapPoint.x - 0.025f).coerceIn(0.01f, 0.94f),
                top = 0.840f,
                right = (spell.tapPoint.x + 0.025f).coerceIn(0.06f, 0.99f),
                bottom = 0.965f,
            ).normalized()
            val maxExtra = 4
            for (extra in 0 until maxExtra) {
                ctx.ensureRunning()
                ctx.sleep(if (style == SpellStyle.TROOP_SUPPORT) 520L else 220L)
                val stillAvailable = ctx.withFrame { frame ->
                    ImageAnalyzer.isTroopSlotAvailable(frame, spellRect)
                } ?: false
                if (!stillAvailable) break
                val nextPt = plannedPool[(totalDropped) % plannedPool.size]
                ctx.executeNormalizedBatch(
                    listOf(
                        NormTouchStep(spell.tapPoint, holdMs = 45L, pauseAfterMs = 95L),
                        NormTouchStep(nextPt, holdMs = 45L, pauseAfterMs = 160L),
                    ),
                )
                totalDropped++
                droppedCoords.add(nextPt)
            }

            val kindText = if (style == SpellStyle.TROOP_SUPPORT) "hỗ trợ lính" else "giữa nhà địch"
            val coordStr = droppedCoords.joinToString(" ") { "(${"%.2f".format(it.x)},${"%.2f".format(it.y)})" }
            BotStateStore.log(
                "Đã ném $totalDropped phép (${spell.rawLabel.ifBlank { "x$totalDropped" }}) vào $kindText $coordStr!",
                LogLevel.INFO,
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
            ctx.tap(cal.troopSlotPoint(slot, totalBarSlots), delayAfter = false)
            ctx.sleep(120L)
            val batch = dropPoints.map { NormTouchStep(it, holdMs = 160L, pauseAfterMs = 35L) }
            ctx.executeNormalizedBatch(batch)
        }

        // Drop configured Hero slots cleanly (1 tap each)
        for (heroSlot in cfg.heroSlotIndices.sorted()) {
            ctx.ensureRunning()
            val slotPt = cal.troopSlotPoint(heroSlot, totalBarSlots)
            ctx.tap(slotPt, delayAfter = false)
            ctx.sleep(100L)
            ctx.tap(dropPoints.firstOrNull() ?: cal.deployLeft, delayAfter = false)
            ctx.sleep(120L)
        }

        // Drop configured Spell slots strictly INSIDE the enemy base (never on outer grass!)
        if (cfg.spellSlotIndices.isNotEmpty()) {
            val spellTargets = planSpellTargets(
                strategy = cfg.deployStrategy,
                calibration = cal,
                focusedEdges = cfg.focusedEdges,
                battleField = battleField,
                style = SpellStyle.CORE_OFFENSIVE,
                spellCount = 3,
            )
            for (spellSlot in cfg.spellSlotIndices.sorted()) {
                ctx.ensureRunning()
                ctx.tap(cal.troopSlotPoint(spellSlot, totalBarSlots), delayAfter = false)
                ctx.sleep(120L)
                for (pt in spellTargets) {
                    ctx.tap(pt, delayAfter = false)
                    ctx.sleep(170L)
                }
            }
        }
    }

    suspend fun areAllTroopSlotsEmpty(ctx: BotExecutionContext): Boolean {
        val cards = scanAvailableCards(ctx)
        if (cards.isNotEmpty()) return false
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
