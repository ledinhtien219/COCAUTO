package com.cocauto.helper

import com.cocauto.helper.data.ExportBundle
import com.cocauto.helper.engine.DeployStrategyEngine
import com.cocauto.helper.model.AspectPreset
import com.cocauto.helper.model.BotConfig
import com.cocauto.helper.model.BotRunMode
import com.cocauto.helper.model.CalibrationProfile
import com.cocauto.helper.model.DeployEdge
import com.cocauto.helper.model.DeployStrategyType
import com.cocauto.helper.model.NormPoint
import com.cocauto.helper.model.NormRect
import com.cocauto.helper.vision.BattleFieldLayout
import com.cocauto.helper.vision.SpellStyle
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationAndDeployStrategyTest {

    @Test
    fun calibrationPresets_matchPhoneAspectRatios() {
        assertEquals(AspectPreset.RATIO_16_9, CalibrationProfile.forScreenDimensions(1920, 1080).preset)
        assertEquals(AspectPreset.RATIO_19_5_9, CalibrationProfile.forScreenDimensions(2340, 1080).preset)
        assertEquals(AspectPreset.RATIO_20_9, CalibrationProfile.forScreenDimensions(2400, 1080).preset)
    }

    @Test
    fun troopSlotPoints_areMonotonicallyIncreasingAndWithinScreen() {
        val profile = CalibrationProfile.forPreset(AspectPreset.RATIO_19_5_9)
        val xs = (1..10).map { profile.troopSlotPoint(it, totalVisibleSlots = 10).x }
        for (i in 1 until xs.size) {
            assertTrue("Expected monotonic troop bar x coordinates", xs[i] > xs[i - 1])
            assertTrue(xs[i] in 0.01f..0.99f)
        }
    }

    @Test
    fun deployStrategies_produceExpectedGeometry() {
        val profile = CalibrationProfile.forPreset(AspectPreset.RATIO_19_5_9)

        val fourSides = DeployStrategyEngine.planDropPoints(
            strategy = DeployStrategyType.FOUR_SIDES_SURROUND,
            calibration = profile,
            focusedEdges = emptySet(),
            pointsPerEdge = 5,
        )
        assertEquals(20, fourSides.size)
        assertTrue(fourSides.all { it.x in 0.05f..0.95f && it.y in 0.05f..0.90f })

        val focused = DeployStrategyEngine.planDropPoints(
            strategy = DeployStrategyType.FOCUSED_DIRECTION,
            calibration = profile,
            focusedEdges = setOf(DeployEdge.NW),
            pointsPerEdge = 5,
        )
        assertEquals(7, focused.size)
        // NW points must lie in the top-left quadrant
        assertTrue(focused.all { it.x <= 0.51f && it.y <= 0.50f })
    }

    @Test
    fun exportBundle_roundTripsThroughJsonCleanly() {
        val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
        val original = ExportBundle(
            config = BotConfig(runMode = BotRunMode.ALTERNATE_BOTH),
            calibration = CalibrationProfile.forPreset(AspectPreset.RATIO_20_9),
        )
        val encoded = json.encodeToString(original)
        val decoded = json.decodeFromString<ExportBundle>(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun planSpellTargets_alwaysLandsStrictlyInsideEnemyBaseNeverOuterGrass() {
        val profile = CalibrationProfile.forPreset(AspectPreset.RATIO_19_5_9)
        val field = BattleFieldLayout(
            baseCenter = NormPoint(0.50f, 0.44f),
            baseBounds = NormRect(0.32f, 0.26f, 0.68f, 0.62f),
            coreClusters = listOf(
                NormPoint(0.50f, 0.44f),
                NormPoint(0.42f, 0.38f),
                NormPoint(0.58f, 0.48f),
            ),
            hasDetectedBuildings = true,
        )

        val offensive = DeployStrategyEngine.planSpellTargets(
            strategy = DeployStrategyType.FOUR_SIDES_SURROUND,
            calibration = profile,
            focusedEdges = emptySet(),
            battleField = field,
            style = SpellStyle.CORE_OFFENSIVE,
            spellCount = 3,
        )
        assertEquals(3, offensive.size)
        assertTrue(offensive.all { it.x in 0.32f..0.68f && it.y in 0.26f..0.62f })

        val support = DeployStrategyEngine.planSpellTargets(
            strategy = DeployStrategyType.FOCUSED_DIRECTION,
            calibration = profile,
            focusedEdges = setOf(DeployEdge.NW, DeployEdge.NE),
            battleField = field,
            style = SpellStyle.TROOP_SUPPORT,
            spellCount = 2,
        )
        assertEquals(2, support.size)
        assertTrue(support.all { it.x in 0.32f..0.68f && it.y in 0.26f..0.62f })

        // Verify wide 19.5:9 troop deploy corners stay inside real grass (not outer forest x < 0.14 or x > 0.86)
        assertTrue(profile.deployLeft.x >= 0.18f)
        assertTrue(profile.deployRight.x <= 0.82f)
    }
}
