package com.cocauto.helper.vision

import android.graphics.Bitmap
import android.graphics.Color
import com.cocauto.helper.model.CalibrationProfile
import com.cocauto.helper.model.NormPoint
import com.cocauto.helper.model.NormRect
import kotlin.math.abs

enum class CardKind {
    TROOP,
    HERO,
    SPELL,
}

enum class SpellStyle {
    CORE_OFFENSIVE, // Lightning, Freeze, Earthquake, Poison, Bat, Skeleton -> drop on inner defenses/core
    TROOP_SUPPORT,  // Heal, Rage, Jump, Haste -> wait for troops to enter walls, drop on fighting troops
}

data class DetectedTroopCard(
    val tapPoint: NormPoint,
    val count: Int,
    val isVisualFallback: Boolean = false,
    val rawLabel: String = "",
    val kind: CardKind = if (isVisualFallback) CardKind.HERO else CardKind.TROOP,
    val spellStyle: SpellStyle = SpellStyle.CORE_OFFENSIVE,
)

/**
 * Automatically detects and classifies every available Troop, Hero, and Spell card on the live
 * Clash of Clans battle bar (bottom strip):
 * 1. Enhanced OCR extracts quantity badges ("x40", "x12", "×2", "x1") for exact tap coordinates + counts.
 * 2. Visual framed-card segmentation detects Hero cards (which have NO "xN" badge).
 * 3. Card classification separates Troops (sky-blue header) vs Heroes (no xN badge) vs Spells
 *    (purple/violet header AND/OR positioned to the right of Heroes in CoC's fixed dock order),
 *    and distinguishes Core Offensive spells from Troop Support spells by potion color!
 */
object AutoTroopBarDetector {

    private val countBadgeRegex = Regex("""(?i)[x×*]\s*([0-9OoIl|]{1,3})""")
    private val trailingCountRegex = Regex("""(?i)^([0-9OoIl|]{1,3})\s*[x×*]$""")

    /**
     * Pure Kotlin parser mapping OCR text lines on the bottom troop bar into sorted [DetectedTroopCard]s.
     */
    fun parseTroopCardsFromOcr(
        lines: List<OcrTextLine>,
        barRoi: NormRect = NormRect(0.02f, 0.79f, 0.98f, 0.99f),
    ): List<DetectedTroopCard> {
        val rawCards = mutableListOf<DetectedTroopCard>()

        for (line in lines) {
            if (line.bounds.centerY < barRoi.top - 0.02f || line.bounds.centerY > barRoi.bottom) continue

            val matches = countBadgeRegex.findAll(line.text).toList()
            if (matches.isNotEmpty()) {
                val totalChars = line.text.length.coerceAtLeast(1).toFloat()
                val lineW = line.bounds.width
                for (m in matches) {
                    val count = parseCountDigits(m.groupValues[1]) ?: continue
                    if (count !in 1..400) continue
                    val midFrac = ((m.range.first + m.range.last + 1) * 0.5f / totalChars).coerceIn(0.05f, 0.95f)
                    // Quantity badges ("x8", "x2") sit in the top-right corner of each card; shift left by 0.013f to true card center!
                    val cx = (line.bounds.left + lineW * midFrac - 0.013f).coerceIn(0.04f, 0.96f)
                    val cy = (line.bounds.bottom + 0.052f).coerceIn(0.885f, 0.940f)
                    rawCards.add(
                        DetectedTroopCard(
                            tapPoint = NormPoint(cx, cy),
                            count = count,
                            isVisualFallback = false,
                            rawLabel = m.value.trim(),
                            kind = CardKind.TROOP,
                        ),
                    )
                }
                continue
            }

            val trailing = trailingCountRegex.matchEntire(line.text.trim())
            if (trailing != null) {
                val count = parseCountDigits(trailing.groupValues[1])
                if (count != null && count in 1..400) {
                    val cx = (line.bounds.centerX - 0.013f).coerceIn(0.04f, 0.96f)
                    val cy = (line.bounds.bottom + 0.052f).coerceIn(0.885f, 0.940f)
                    rawCards.add(
                        DetectedTroopCard(
                            tapPoint = NormPoint(cx, cy),
                            count = count,
                            isVisualFallback = false,
                            rawLabel = line.text.trim(),
                            kind = CardKind.TROOP,
                        ),
                    )
                }
            }
        }

        return dedupCardsLeftToRight(rawCards)
    }

    /**
     * Pure Kotlin card classifier combining visual header colors with Clash of Clans's guaranteed
     * left-to-right dock ordering: `[Troops] -> [Siege/CC] -> [Heroes (no xN)] -> [Spells (purple / x1..x14)]`.
     */
    fun classifyDetectedCards(
        cards: List<DetectedTroopCard>,
        colorInspector: (DetectedTroopCard) -> CardHeaderColorStats,
    ): List<DetectedTroopCard> {
        val sorted = dedupCardsLeftToRight(cards)
        if (sorted.isEmpty()) return emptyList()

        // Pre-inspect every card's header color so:
        // 1) Sky-blue header cards are ALWAYS TROOP (never overridden by rightOfHero!)
        // 2) Purple/violet header cards are ALWAYS SPELL (even when OCR missed tiny "x2"!)
        // 3) Only non-blue, non-purple visual cards (Heroes & Clan Castle) set firstHeroX!
        val colorMap = sorted.associateWith { colorInspector(it) }
        val firstHeroX = sorted.firstOrNull { card ->
            val c = colorMap[card] ?: CardHeaderColorStats()
            card.isVisualFallback && !c.looksLikePurpleSpellHeader && c.blueTroopVotes < 6
        }?.tapPoint?.x
        var seenSpell = false

        return sorted.map { card ->
            val colors = colorMap[card] ?: CardHeaderColorStats()
            val clearlySkyBlueTroop = colors.blueTroopVotes >= 6 && colors.blueTroopVotes > colors.purpleSpellVotes
            if (card.isVisualFallback) {
                when {
                    colors.looksLikePurpleSpellHeader -> {
                        seenSpell = true
                        val style = if (colors.looksLikeSupportPotion) {
                            SpellStyle.TROOP_SUPPORT
                        } else {
                            SpellStyle.CORE_OFFENSIVE
                        }
                        card.copy(
                            count = card.count.coerceAtLeast(1),
                            kind = CardKind.SPELL,
                            spellStyle = style,
                            rawLabel = if (card.rawLabel == "Tướng" || card.rawLabel.isBlank()) "x${card.count.coerceAtLeast(1)}" else card.rawLabel,
                        )
                    }

                    clearlySkyBlueTroop -> {
                        // NEVER fabricate fake count=8 when OCR missed the count (causes over-tapping into Spells
                        // via CoC's auto-select-next-card!). Keep count=1 + isVisualFallback=true so
                        // DeployStrategyEngine deploys it safely 1-by-1 while its sky-blue header stays active!
                        card.copy(
                            count = card.count.coerceAtLeast(1),
                            kind = CardKind.TROOP,
                            rawLabel = if (card.rawLabel == "Tướng" || card.rawLabel.isBlank()) "lính" else card.rawLabel,
                        )
                    }

                    else -> {
                        card.copy(
                            count = 1, // Heroes & Clan Castle are ALWAYS dropped with 1 crisp tap!
                            kind = CardKind.HERO,
                            rawLabel = if (card.rawLabel == "card" || card.rawLabel.isBlank()) "Tướng" else card.rawLabel,
                        )
                    }
                }
            } else {
                val rightOfHero = firstHeroX != null && card.tapPoint.x > firstHeroX + 0.02f
                val isSpell = !clearlySkyBlueTroop && card.count <= 14 && (
                    colors.looksLikePurpleSpellHeader ||
                        rightOfHero ||
                        (seenSpell && colors.blueTroopVotes < 6)
                    )
                if (isSpell) {
                    seenSpell = true
                    val style = if (colors.looksLikeSupportPotion) {
                        SpellStyle.TROOP_SUPPORT
                    } else {
                        SpellStyle.CORE_OFFENSIVE
                    }
                    card.copy(kind = CardKind.SPELL, spellStyle = style)
                } else {
                    card.copy(kind = CardKind.TROOP)
                }
            }
        }
    }

    /**
     * Full live detection combining OCR quantity badges + visual active-card fallback (Heroes)
     * + color/position classification into TROOP / HERO / SPELL.
     */
    suspend fun detectAvailableCards(
        frame: Bitmap,
        calibration: CalibrationProfile,
        ocrEngine: OcrEngine,
    ): List<DetectedTroopCard> {
        val barScanRoi = NormRect(
            left = 0.02f,
            top = (calibration.troopBarRoi.top - 0.045f).coerceIn(0.76f, 0.84f),
            right = 0.98f,
            bottom = 0.992f,
        ).normalized()

        val ocr = ocrEngine.recognizeRoi(frame, barScanRoi, enhance = true)
        val ocrCards = parseTroopCardsFromOcr(ocr.lines, barScanRoi)

        val activeOcrCards = ocrCards.filter { card ->
            val cardRect = NormRect(
                left = (card.tapPoint.x - 0.028f).coerceIn(0.01f, 0.94f),
                top = (card.tapPoint.y - 0.042f).coerceIn(0.80f, 0.92f),
                right = (card.tapPoint.x + 0.028f).coerceIn(0.06f, 0.99f),
                bottom = (card.tapPoint.y + 0.042f).coerceIn(0.88f, 0.99f),
            ).normalized()
            ImageAnalyzer.isTroopSlotAvailable(frame, cardRect)
        }

        val visualCards = detectVisualActiveCards(frame, barScanRoi)
        val merged = mutableListOf<DetectedTroopCard>()
        merged.addAll(activeOcrCards)
        for (vc in visualCards) {
            val overlapsExisting = merged.any { abs(it.tapPoint.x - vc.tapPoint.x) < 0.048f }
            if (!overlapsExisting) {
                // Dedicated per-card badge OCR if the full-bar OCR missed tiny "x2" / "x4" / "x8" text!
                val badgeRoi = NormRect(
                    left = (vc.tapPoint.x - 0.032f).coerceIn(0.01f, 0.94f),
                    top = 0.808f,
                    right = (vc.tapPoint.x + 0.034f).coerceIn(0.06f, 0.99f),
                    bottom = 0.872f,
                ).normalized()
                val badgeOcr = ocrEngine.recognizeRoi(frame, badgeRoi, enhance = true)
                val recovered = parseTroopCardsFromOcr(badgeOcr.lines, badgeRoi).firstOrNull()
                if (recovered != null) {
                    merged.add(
                        vc.copy(
                            count = recovered.count,
                            isVisualFallback = false,
                            rawLabel = recovered.rawLabel,
                            kind = CardKind.TROOP,
                        ),
                    )
                } else {
                    merged.add(vc)
                }
            }
        }

        return classifyDetectedCards(merged) { card ->
            ImageAnalyzer.inspectBattleCardColors(frame, card.tapPoint)
        }
    }

    private fun detectVisualActiveCards(frame: Bitmap, barRoi: NormRect): List<DetectedTroopCard> {
        if (frame.isRecycled || frame.width < 200 || frame.height < 120) return emptyList()

        // 128 horizontal columns cleanly resolves tight 21:9 ultrawide cards (~7 cols/card) including
        // dark-armored P.E.K.K.A, gray-skull Wall Breakers, and glass-bottle Heal Spells!
        val cols = 128
        val startX = (barRoi.left * frame.width).toInt().coerceIn(0, frame.width - 2)
        val endX = (barRoi.right * frame.width).toInt().coerceIn(startX + 10, frame.width - 1)
        val headerYs = floatArrayOf(0.826f, 0.834f, 0.842f, 0.850f)
        val bodyYs = floatArrayOf(0.876f, 0.896f, 0.916f, 0.936f, 0.955f)

        val hsv = FloatArray(3)
        val colActive = BooleanArray(cols)
        val colStrongHeader = BooleanArray(cols)

        for (c in 0 until cols) {
            val x = (startX + ((endX - startX) * (c + 0.5f) / cols)).toInt().coerceIn(0, frame.width - 1)
            var hdrVib = 0
            for (ny in headerYs) {
                val y = (ny * frame.height).toInt().coerceIn(0, frame.height - 1)
                Color.colorToHSV(frame.getPixel(x, y), hsv)
                val h = hsv[0]; val s = hsv[1]; val v = hsv[2]
                val isGrassOrForest = h in 58f..135f && s < 0.72f && v < 0.80f
                if (!isGrassOrForest && s >= 0.28f && v >= 0.28f) {
                    hdrVib++
                }
            }
            var bodyNonEmpty = 0
            for (ny in bodyYs) {
                val y = (ny * frame.height).toInt().coerceIn(0, frame.height - 1)
                Color.colorToHSV(frame.getPixel(x, y), hsv)
                val h = hsv[0]; val s = hsv[1]; val v = hsv[2]
                val isGrassOrForest = h in 58f..135f && s < 0.72f && v < 0.80f
                // Accept vibrant artwork, bright skull/wings (Wall Breaker/Healer), OR tinted dark armor (P.E.K.K.A)
                val isArtwork = !isGrassOrForest && (
                    (s >= 0.22f && v >= 0.20f) ||
                        (s < 0.22f && v >= 0.55f)
                    )
                if (isArtwork) bodyNonEmpty++
            }
            colStrongHeader[c] = hdrVib >= 3
            colActive[c] = (hdrVib >= 2 && bodyNonEmpty >= 2) || (hdrVib >= 3 && bodyNonEmpty >= 1)
        }

        // Bridge 1-column portrait shadows (e.g. Wall Breaker dark eye sockets) ONLY where top header is solid
        for (c in 1 until cols - 1) {
            if (!colActive[c] && colActive[c - 1] && colActive[c + 1] && colStrongHeader[c]) {
                colActive[c] = true
            }
        }

        val cards = mutableListOf<DetectedTroopCard>()
        var runStart = -1
        for (c in 0..cols) {
            val active = if (c < cols) colActive[c] else false
            if (active && runStart < 0) {
                runStart = c
            } else if (!active && runStart >= 0) {
                val runLen = c - runStart
                if (runLen >= 4) {
                    val leftNorm = barRoi.left + (barRoi.width * runStart / cols)
                    val rightNorm = barRoi.left + (barRoi.width * c / cols)
                    val segW = rightNorm - leftNorm
                    val subCount = kotlin.math.round(segW / 0.062f).toInt().coerceIn(1, 12)
                    val stepW = segW / subCount
                    for (k in 0 until subCount) {
                        val cx = (leftNorm + stepW * (k + 0.5f)).coerceIn(0.05f, 0.95f)
                        cards.add(
                            DetectedTroopCard(
                                tapPoint = NormPoint(cx, 0.905f),
                                count = 1,
                                isVisualFallback = true,
                                rawLabel = "Tướng",
                                kind = CardKind.HERO,
                            ),
                        )
                    }
                }
                runStart = -1
            }
        }
        return cards
    }

    private fun parseCountDigits(raw: String): Int? {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                in '0'..'9' -> sb.append(ch)
                'O', 'o' -> sb.append('0')
                'I', 'l', '|' -> sb.append('1')
            }
        }
        return sb.toString().toIntOrNull()
    }

    private fun dedupCardsLeftToRight(cards: List<DetectedTroopCard>): List<DetectedTroopCard> {
        val sorted = cards.sortedBy { it.tapPoint.x }
        val result = mutableListOf<DetectedTroopCard>()
        for (card in sorted) {
            val existingIdx = result.indexOfFirst { abs(it.tapPoint.x - card.tapPoint.x) < 0.048f }
            if (existingIdx < 0) {
                result.add(card)
            } else if (result[existingIdx].isVisualFallback && !card.isVisualFallback) {
                result[existingIdx] = card
            }
        }
        return result
    }
}
