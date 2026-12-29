package com.cocauto.helper

import com.cocauto.helper.model.NormPoint
import com.cocauto.helper.model.NormRect
import com.cocauto.helper.vision.AutoTroopBarDetector
import com.cocauto.helper.vision.CardHeaderColorStats
import com.cocauto.helper.vision.CardKind
import com.cocauto.helper.vision.DetectedTroopCard
import com.cocauto.helper.vision.OcrTextLine
import com.cocauto.helper.vision.ResourceParser
import com.cocauto.helper.vision.SpellStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoTroopBarDetectorTest {

    @Test
    fun parseTroopCardsFromOcr_extractsAllAvailableTroopsAndCounts() {
        val lines = listOf(
            OcrTextLine("x30", NormRect(0.28f, 0.82f, 0.34f, 0.855f)),
            OcrTextLine("x25", NormRect(0.37f, 0.82f, 0.43f, 0.855f)),
            OcrTextLine("×8  x4", NormRect(0.46f, 0.82f, 0.62f, 0.855f)),
        )

        val cards = AutoTroopBarDetector.parseTroopCardsFromOcr(lines)
        assertEquals(4, cards.size)
        assertEquals(30, cards[0].count)
        assertEquals(25, cards[1].count)
        assertEquals(8, cards[2].count)
        assertEquals(4, cards[3].count)
        // Sorted strictly left-to-right and tap targets land in lower troop card body
        for (i in 1 until cards.size) {
            assertTrue(cards[i].tapPoint.x > cards[i - 1].tapPoint.x)
        }
        assertTrue(cards.all { it.tapPoint.y in 0.87f..0.95f })
    }

    @Test
    fun shieldDialogAndAttackMenuMatchers_workForVietnameseAndEnglish() {
        assertTrue(ResourceParser.isShieldWarningDialogText("Tấn công sẽ giảm thời gian Khiên của bạn!"))
        assertTrue(ResourceParser.isShieldWarningDialogText("Attacking will disable your Shield"))
        assertTrue(ResourceParser.isScoutBannerText("Chiến lợi phẩm khả dụng:"))
        assertTrue(ResourceParser.isScoutBannerText("Available Loot:"))
        assertTrue(ResourceParser.isAttackMenuText("Tìm trận 170"))
        assertTrue(ResourceParser.isAttackMenuText("Tấn công!"))
        assertFalse(ResourceParser.isAttackMenuText("Chơi đơn"))
        assertFalse(ResourceParser.isAttackMenuText("Edit Army"))
    }

    @Test
    fun classifyDetectedCards_separatesTroopsHeroesOffensiveAndSupportSpells() {
        val raw = listOf(
            DetectedTroopCard(NormPoint(0.18f, 0.91f), count = 40, isVisualFallback = false, rawLabel = "x40"),
            DetectedTroopCard(NormPoint(0.26f, 0.91f), count = 60, isVisualFallback = false, rawLabel = "x60"),
            DetectedTroopCard(NormPoint(0.35f, 0.91f), count = 6, isVisualFallback = true, rawLabel = "card"), // Hero
            DetectedTroopCard(NormPoint(0.44f, 0.91f), count = 2, isVisualFallback = false, rawLabel = "x2"), // Lightning
            DetectedTroopCard(NormPoint(0.52f, 0.91f), count = 2, isVisualFallback = false, rawLabel = "x2"), // Heal
        )

        val classified = AutoTroopBarDetector.classifyDetectedCards(raw) { card ->
            when {
                card.tapPoint.x < 0.30f -> CardHeaderColorStats(blueTroopVotes = 18) // Sky-blue troop header
                card.tapPoint.x < 0.40f -> CardHeaderColorStats(blueTroopVotes = 8, purpleSpellVotes = 27, goldHeaderVotes = 45, yellowHealVotes = 16) // Real Barbarian King header!
                card.tapPoint.x in 0.40f..0.48f -> CardHeaderColorStats(purpleSpellVotes = 48, cyanOffensiveVotes = 15) // Purple + cyan Lightning
                else -> CardHeaderColorStats(purpleSpellVotes = 50, yellowHealVotes = 16) // Purple + yellow Heal
            }
        }

        assertEquals(CardKind.TROOP, classified[0].kind)
        assertEquals(CardKind.TROOP, classified[1].kind)
        assertEquals(CardKind.HERO, classified[2].kind)
        assertEquals(1, classified[2].count) // Heroes MUST drop with 1 single tap!
        assertEquals(CardKind.SPELL, classified[3].kind)
        assertEquals(SpellStyle.CORE_OFFENSIVE, classified[3].spellStyle)
        assertEquals(CardKind.SPELL, classified[4].kind)
        assertEquals(SpellStyle.TROOP_SUPPORT, classified[4].spellStyle)
    }

    @Test
    fun classifyDetectedCards_neverMisclassifiesVisualFallbackPurpleSpellAsHero() {
        val raw = listOf(
            DetectedTroopCard(NormPoint(0.18f, 0.91f), count = 8, isVisualFallback = false, rawLabel = "x8"),
            DetectedTroopCard(NormPoint(0.31f, 0.91f), count = 1, isVisualFallback = true, rawLabel = "Tướng"), // Clan Castle
            DetectedTroopCard(NormPoint(0.38f, 0.91f), count = 1, isVisualFallback = true, rawLabel = "Tướng"), // Heal Spell whose OCR missed x2
        )

        val classified = AutoTroopBarDetector.classifyDetectedCards(raw) { card ->
            when {
                card.tapPoint.x < 0.25f -> CardHeaderColorStats(blueTroopVotes = 24, purpleSpellVotes = 0)
                card.tapPoint.x < 0.34f -> CardHeaderColorStats(blueTroopVotes = 0, purpleSpellVotes = 0) // Cyan CC
                else -> CardHeaderColorStats(blueTroopVotes = 0, purpleSpellVotes = 22, yellowHealVotes = 14) // Purple Heal
            }
        }

        assertEquals(CardKind.TROOP, classified[0].kind)
        assertEquals(CardKind.HERO, classified[1].kind)
        assertEquals(CardKind.SPELL, classified[2].kind)
        assertEquals(SpellStyle.TROOP_SUPPORT, classified[2].spellStyle)
    }

    @Test
    fun classifyDetectedCards_neverMisclassifiesSkyBlueTroopAsSpell() {
        val raw = listOf(
            DetectedTroopCard(NormPoint(0.18f, 0.91f), count = 8, isVisualFallback = false, rawLabel = "x8"),
            DetectedTroopCard(NormPoint(0.24f, 0.91f), count = 2, isVisualFallback = false, rawLabel = "x2"),
            DetectedTroopCard(NormPoint(0.30f, 0.91f), count = 1, isVisualFallback = false, rawLabel = "x1"), // Healer
            DetectedTroopCard(NormPoint(0.36f, 0.91f), count = 2, isVisualFallback = false, rawLabel = "x2"), // Archer
            DetectedTroopCard(NormPoint(0.43f, 0.91f), count = 1, isVisualFallback = true, rawLabel = "Tướng"), // CC
            DetectedTroopCard(NormPoint(0.50f, 0.91f), count = 1, isVisualFallback = true, rawLabel = "Tướng"), // King
            DetectedTroopCard(NormPoint(0.57f, 0.91f), count = 2, isVisualFallback = false, rawLabel = "x2"), // Heal
        )

        val classified = AutoTroopBarDetector.classifyDetectedCards(raw) { card ->
            when {
                card.tapPoint.x < 0.40f -> CardHeaderColorStats(blueTroopVotes = 24, purpleSpellVotes = 0) // Troops
                card.tapPoint.x < 0.54f -> CardHeaderColorStats(blueTroopVotes = 0, purpleSpellVotes = 0) // CC + King
                else -> CardHeaderColorStats(blueTroopVotes = 0, purpleSpellVotes = 24, yellowHealVotes = 16) // Heal
            }
        }

        assertEquals(4, classified.count { it.kind == CardKind.TROOP })
        assertEquals(2, classified.count { it.kind == CardKind.HERO })
        assertEquals(1, classified.count { it.kind == CardKind.SPELL })
        assertEquals(SpellStyle.TROOP_SUPPORT, classified.first { it.kind == CardKind.SPELL }.spellStyle)
    }

    @Test
    fun classifyDetectedCards_recognizesMinionPrinceAsHeroAndKeepsFallbackTroopCountSafe() {
        // Mirrors real live screenshot bar: WB(x2), Archer(x6), PEKKA(visual fallback), MinionPrince(visual purple bg), Rage(x2), Heal(x1), Poison(x1)
        val raw = listOf(
            DetectedTroopCard(NormPoint(0.24f, 0.91f), count = 1, isVisualFallback = true, rawLabel = "Tướng"), // PEKKA missed OCR
            DetectedTroopCard(NormPoint(0.31f, 0.91f), count = 2, isVisualFallback = false, rawLabel = "x2"),
            DetectedTroopCard(NormPoint(0.38f, 0.91f), count = 6, isVisualFallback = false, rawLabel = "x6"),
            DetectedTroopCard(NormPoint(0.50f, 0.91f), count = 1, isVisualFallback = true, rawLabel = "Tướng"), // Minion Prince (high-sat hero bg)
            DetectedTroopCard(NormPoint(0.57f, 0.91f), count = 2, isVisualFallback = false, rawLabel = "x2"), // Rage
            DetectedTroopCard(NormPoint(0.63f, 0.91f), count = 1, isVisualFallback = true, rawLabel = "Tướng"), // Heal missed OCR (still SPELL!)
            DetectedTroopCard(NormPoint(0.70f, 0.91f), count = 1, isVisualFallback = false, rawLabel = "x1"), // Poison
        )

        val classified = AutoTroopBarDetector.classifyDetectedCards(raw) { card ->
            when {
                card.tapPoint.x < 0.42f -> CardHeaderColorStats(blueTroopVotes = 40, purpleSpellVotes = 0)
                card.tapPoint.x < 0.54f -> CardHeaderColorStats(blueTroopVotes = 0, purpleSpellVotes = 40, highSatHeroVotes = 14) // Minion Prince
                else -> CardHeaderColorStats(blueTroopVotes = 0, purpleSpellVotes = 55, highSatHeroVotes = 0) // Rage / Heal / Poison
            }
        }

        // Visual fallback PEKKA must stay count=1 (never fake count=8 that leaks into spells!)
        assertEquals(CardKind.TROOP, classified[0].kind)
        assertEquals(1, classified[0].count)
        assertTrue(classified[0].isVisualFallback)

        // Minion Prince (visual, no xN, strictly left of OCR Spells) -> HERO
        assertEquals(CardKind.HERO, classified[3].kind)

        // All 3 Spells -> SPELL (100% skipped by DeployStrategyEngine!)
        assertEquals(3, classified.count { it.kind == CardKind.SPELL })
    }
}
