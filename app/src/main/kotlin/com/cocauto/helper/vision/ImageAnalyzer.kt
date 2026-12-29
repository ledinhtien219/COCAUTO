package com.cocauto.helper.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import com.cocauto.helper.model.CalibrationProfile
import com.cocauto.helper.model.CurrencyType
import com.cocauto.helper.model.NormPoint
import com.cocauto.helper.model.NormRect
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Spatial analysis of a live zoomed-out enemy base frame so:
 * - Spells ALWAYS land directly on enemy defenses/core buildings & advancing troops inside the base
 * - Troops ALWAYS land on real outer green grass hugging the enemy base (never in outer forest/river!)
 */
data class BattleFieldLayout(
    val baseCenter: NormPoint,
    val baseBounds: NormRect,
    val coreClusters: List<NormPoint>,
    val hasDetectedBuildings: Boolean,
)

data class CardHeaderColorStats(
    val blueTroopVotes: Int = 0,
    val purpleSpellVotes: Int = 0,
    val goldHeaderVotes: Int = 0,
    val highSatHeroVotes: Int = 0,
    val yellowHealVotes: Int = 0,
    val magentaRageVotes: Int = 0,
    val cyanOffensiveVotes: Int = 0,
    val greenJumpVotes: Int = 0,
) {
    /**
     * Spell cards have a flat lavender-indigo top header strip (~50/84 purple at S ≈ 0.55..0.68, 0 gold, 0 high-sat).
     * Hero cards have either golden crown/face pixels (King/Queen/Warden: gold > 8) OR electric high-saturation
     * hero backdrop pixels (Minion Prince: S >= 0.76, highSatHeroVotes >= 6) — cleanly separating ALL Heroes from ALL Spells!
     */
    val looksLikePurpleSpellHeader: Boolean
        get() = purpleSpellVotes >= 10 &&
            purpleSpellVotes > blueTroopVotes &&
            goldHeaderVotes <= 8 &&
            highSatHeroVotes < 6 &&
            purpleSpellVotes >= goldHeaderVotes * 2
    val looksLikeSupportPotion: Boolean
        get() = (yellowHealVotes >= 5 || magentaRageVotes >= 6 || greenJumpVotes >= 6) &&
            (yellowHealVotes + magentaRageVotes + greenJumpVotes) >= cyanOffensiveVotes
}

/**
 * Lightweight pure-Kotlin computer vision helpers operating on Android Bitmaps:
 * - Safe normalized ROI cropping & OCR contrast enhancement
 * - HSV classification for clouds, loading screens, troop availability, and currency icons
 * - Collector bubble hotspot scanning across the Home/Builder village
 * - Downscaled Normalized Cross-Correlation (NCC) template matching
 */
object ImageAnalyzer {

    fun cropNormalized(source: Bitmap, rect: NormRect): Bitmap? {
        if (source.isRecycled || source.width < 10 || source.height < 10) return null
        val norm = rect.normalized()
        val x = (norm.left * source.width).toInt().coerceIn(0, source.width - 2)
        val y = (norm.top * source.height).toInt().coerceIn(0, source.height - 2)
        val w = ((norm.right - norm.left) * source.width).toInt().coerceIn(2, source.width - x)
        val h = ((norm.bottom - norm.top) * source.height).toInt().coerceIn(2, source.height - y)
        return runCatching { Bitmap.createBitmap(source, x, y, w, h) }.getOrNull()
    }

    /**
     * Upscales small UI crops 2x and increases contrast slightly to make Clash of Clans'
     * white-with-black-outline font much sharper for ML Kit OCR.
     */
    fun enhanceForOcr(crop: Bitmap): Bitmap {
        val scale = if (crop.width < 420) 2 else 1
        val outW = (crop.width * scale).coerceAtLeast(32)
        val outH = (crop.height * scale).coerceAtLeast(32)
        val scaled = if (scale > 1) {
            Bitmap.createScaledBitmap(crop, outW, outH, true)
        } else {
            crop.copy(Bitmap.Config.ARGB_8888, false)
        }

        val result = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val contrast = 1.28f
        val translate = (-0.5f * contrast + 0.5f) * 255f
        val matrix = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f,
            )
        )
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(matrix)
        }
        canvas.drawBitmap(scaled, 0f, 0f, paint)
        if (scaled !== crop) {
            scaled.recycle()
        }
        return result
    }

    /**
     * Detects full-screen bright white matchmaking clouds (checking both center and outer edges
     * with strict brightness V >= 0.90 so centered cream/white dialog popups like "Welcome Back"
     * surrounded by dimmed village grass are NEVER misclassified as clouds!).
     */
    fun isCloudSearchScreen(frame: Bitmap): Boolean {
        val fullStats = sampleRegionHsv(frame, NormRect(0.05f, 0.08f, 0.95f, 0.92f), gridCols = 14, gridRows = 10)
        if (fullStats.whiteCloudRatio < 0.72f) return false
        val leftEdge = sampleRegionHsv(frame, NormRect(0.03f, 0.15f, 0.15f, 0.85f), gridCols = 4, gridRows = 8)
        val rightEdge = sampleRegionHsv(frame, NormRect(0.85f, 0.15f, 0.97f, 0.85f), gridCols = 4, gridRows = 8)
        return leftEdge.whiteCloudRatio >= 0.65f && rightEdge.whiteCloudRatio >= 0.65f
    }

    /**
     * Detects dark/black screen during app launch or scene transition.
     */
    fun isDarkLoadingScreen(frame: Bitmap): Boolean {
        val stats = sampleRegionHsv(frame, NormRect(0.15f, 0.15f, 0.85f, 0.85f), gridCols = 12, gridRows = 8)
        return stats.darkRatio >= 0.85f
    }

    /**
     * Checks whether a troop slot still has color saturation (available) vs turned grayscale (empty).
     */
    fun isTroopSlotAvailable(frame: Bitmap, slotRect: NormRect): Boolean {
        val stats = sampleRegionHsv(frame, slotRect, gridCols = 8, gridRows = 8)
        // Available slots contain saturated character artwork or colorful backgrounds
        return stats.colorfulRatio >= 0.20f && stats.avgSaturation >= 0.19f
    }

    /**
     * Estimates how full (0..100%) a Home Village resource bar (Gold, Elixir, Dark Elixir) is
     * by sampling colored bar pixels along the upper/lower strips of [barRoi] (dodging centered digits
     * and the rightmost resource coin/drop icon). Works at any Town Hall level without manual capacity input.
     */
    fun measureStorageBarFillPercent(
        frame: Bitmap,
        barRoi: NormRect,
        currency: CurrencyType,
    ): Int {
        if (frame.isRecycled || frame.width < 100 || frame.height < 100) return 0
        val norm = barRoi.normalized()
        // Sample the bar interior excluding the rightmost ~16% icon area
        val leftPx = (norm.left * frame.width).toInt().coerceIn(0, frame.width - 2)
        val rightPx = ((norm.left + norm.width * 0.84f) * frame.width).toInt().coerceIn(leftPx + 4, frame.width - 1)
        val topPx = (norm.top * frame.height).toInt().coerceIn(0, frame.height - 2)
        val bottomPx = (norm.bottom * frame.height).toInt().coerceIn(topPx + 4, frame.height - 1)
        val barH = bottomPx - topPx

        // Sample upper & lower strips to avoid white outline text numbers in the vertical center
        val sampleRows = listOf(
            (topPx + barH * 0.20f).toInt().coerceIn(topPx, bottomPx),
            (topPx + barH * 0.28f).toInt().coerceIn(topPx, bottomPx),
            (topPx + barH * 0.76f).toInt().coerceIn(topPx, bottomPx),
            (topPx + barH * 0.84f).toInt().coerceIn(topPx, bottomPx),
        )

        val cols = 28
        val hsv = FloatArray(3)
        var filledCols = 0

        for (c in 0 until cols) {
            val x = (leftPx + ((rightPx - leftPx) * (c + 0.5f) / cols)).toInt().coerceIn(0, frame.width - 1)
            var matchedInCol = false
            for (y in sampleRows) {
                Color.colorToHSV(frame.getPixel(x, y), hsv)
                val h = hsv[0]
                val s = hsv[1]
                val v = hsv[2]
                val isFilled = when (currency) {
                    CurrencyType.GOLD -> h in 30f..62f && s >= 0.48f && v >= 0.55f
                    CurrencyType.ELIXIR -> h in 275f..338f && s >= 0.42f && v >= 0.42f
                    CurrencyType.DARK_ELIXIR -> h in 205f..285f && s >= 0.18f && v in 0.16f..0.48f
                    CurrencyType.GEMS -> false
                    CurrencyType.UNKNOWN -> s >= 0.45f && v >= 0.50f
                }
                if (isFilled) {
                    matchedInCol = true
                    break
                }
            }
            if (matchedInCol) filledCols++
        }

        return ((filledCols * 100f) / cols).toInt().coerceIn(0, 100)
    }

    /**
     * Locates Clash of Clans's vivid green circular checkmark button ("✓") displayed above a newly
     * placed building blueprint so the bot can confirm construction cleanly.
     */
    fun findGreenCheckmarkButton(frame: Bitmap): NormPoint? {
        if (frame.isRecycled || frame.width < 120 || frame.height < 80) return null

        val hsv = FloatArray(3)
        val left = (frame.width * 0.16f).toInt()
        val right = (frame.width * 0.84f).toInt()
        val top = (frame.height * 0.14f).toInt()
        val bottom = (frame.height * 0.80f).toInt()
        val step = (frame.width / 120).coerceIn(8, 22)

        val greenHits = mutableListOf<Pair<Int, Int>>()
        var y = top
        while (y < bottom) {
            var x = left
            while (x < right) {
                Color.colorToHSV(frame.getPixel(x, y), hsv)
                val h = hsv[0]
                val s = hsv[1]
                val v = hsv[2]
                // Bright saturated lime-emerald button (distinct from duller background grass)
                if (h in 92f..146f && s >= 0.62f && v >= 0.62f) {
                    greenHits.add(x to y)
                }
                x += step
            }
            y += step
        }
        if (greenHits.size < 4) return null

        // Find the densest local cluster within ~4% screen radius
        val clusterRadius = frame.width * 0.042
        var bestCluster: List<Pair<Int, Int>> = emptyList()
        for (pt in greenHits) {
            val neighbors = greenHits.filter { other ->
                hypot((other.first - pt.first).toDouble(), (other.second - pt.second).toDouble()) <= clusterRadius
            }
            if (neighbors.size > bestCluster.size) {
                bestCluster = neighbors
            }
        }
        if (bestCluster.size < 4) return null

        val avgX = bestCluster.map { it.first }.average().toFloat() / frame.width
        val avgY = bestCluster.map { it.second }.average().toFloat() / frame.height
        return NormPoint(avgX.coerceIn(0.10f, 0.90f), avgY.coerceIn(0.10f, 0.85f))
    }

    /**
     * Identifies whether a cost icon right next to a price text is Gold, Elixir, Dark Elixir, or Gems
     * by examining HSV pixel votes slightly to the right/around [costBounds].
     */
    fun detectCurrencyForCost(frame: Bitmap, costBounds: NormRect): CurrencyType {
        if (frame.isRecycled || frame.width < 10 || frame.height < 10) return CurrencyType.UNKNOWN
        val iconRect = NormRect(
            left = (costBounds.right - 0.004f).coerceIn(0f, 0.96f),
            top = (costBounds.top - 0.008f).coerceIn(0f, 0.96f),
            right = (costBounds.right + 0.042f).coerceIn(0.02f, 0.995f),
            bottom = (costBounds.bottom + 0.008f).coerceIn(0.02f, 0.995f),
        ).normalized()

        val hsv = FloatArray(3)
        var goldVotes = 0
        var elixirVotes = 0
        var gemVotes = 0
        var darkVotes = 0
        val startX = (iconRect.left * frame.width).toInt().coerceIn(0, frame.width - 1)
        val endX = (iconRect.right * frame.width).toInt().coerceIn(startX + 1, frame.width)
        val startY = (iconRect.top * frame.height).toInt().coerceIn(0, frame.height - 1)
        val endY = (iconRect.bottom * frame.height).toInt().coerceIn(startY + 1, frame.height)

        val stepX = ((endX - startX) / 10).coerceAtLeast(1)
        val stepY = ((endY - startY) / 10).coerceAtLeast(1)

        var y = startY
        while (y < endY) {
            var x = startX
            while (x < endX) {
                Color.colorToHSV(frame.getPixel(x, y), hsv)
                val h = hsv[0]
                val s = hsv[1]
                val v = hsv[2]
                when {
                    h in 95f..158f && s >= 0.45f && v >= 0.45f -> gemVotes++
                    h in 32f..64f && s >= 0.45f && v >= 0.55f -> goldVotes++
                    (h in 275f..340f) && s >= 0.38f && v >= 0.40f -> elixirVotes++
                    v in 0.04f..0.28f && s <= 0.45f -> darkVotes++
                }
                x += stepX
            }
            y += stepY
        }

        return when {
            gemVotes >= 5 && gemVotes >= goldVotes && gemVotes >= elixirVotes -> CurrencyType.GEMS
            goldVotes >= 6 && goldVotes >= elixirVotes -> CurrencyType.GOLD
            elixirVotes >= 6 && elixirVotes > goldVotes -> CurrencyType.ELIXIR
            darkVotes >= 14 -> CurrencyType.DARK_ELIXIR
            else -> CurrencyType.UNKNOWN
        }
    }

    /**
     * Checks whether an upgrade price label (e.g. "200 000" or "1 000") is rendered in Clash of Clans's
     * bright coral/red unaffordable text color (meaning the player lacks enough resources right now).
     */
    fun isCostTextRedUnaffordable(frame: Bitmap, costBounds: NormRect): Boolean {
        if (frame.isRecycled || frame.width < 10 || frame.height < 10) return false
        val norm = costBounds.normalized()
        val startX = (norm.left * frame.width).toInt().coerceIn(0, frame.width - 1)
        val endX = (norm.right * frame.width).toInt().coerceIn(startX + 1, frame.width)
        val startY = (norm.top * frame.height).toInt().coerceIn(0, frame.height - 1)
        val endY = (norm.bottom * frame.height).toInt().coerceIn(startY + 1, frame.height)

        val hsv = FloatArray(3)
        var redVotes = 0
        var total = 0
        val cols = 12
        val rows = 6

        for (r in 0 until rows) {
            val py = (startY + ((endY - startY) * (r + 0.5f) / rows)).toInt().coerceIn(0, frame.height - 1)
            for (c in 0 until cols) {
                val px = (startX + ((endX - startX) * (c + 0.5f) / cols)).toInt().coerceIn(0, frame.width - 1)
                Color.colorToHSV(frame.getPixel(px, py), hsv)
                val h = hsv[0]
                val s = hsv[1]
                val v = hsv[2]
                total++
                if ((h <= 18f || h >= 342f) && s >= 0.42f && v >= 0.55f) {
                    redVotes++
                }
            }
        }
        return total > 0 && (redVotes >= 5 || redVotes.toFloat() / total >= 0.08f)
    }

    /**
     * Scans the central village area for floating resource collector bubbles (Gold coin,
     * Elixir droplet, Dark Elixir droplet framed by a bright round white/cream speech halo).
     * Returns deduplicated normalized tap points.
     */
    fun findCollectorBubblePoints(frame: Bitmap, maxPoints: Int = 12): List<NormPoint> {
        if (frame.isRecycled || frame.width < 120 || frame.height < 80) return emptyList()

        val hsv = FloatArray(3)
        val scanLeft = (frame.width * 0.10f).toInt()
        val scanRight = (frame.width * 0.86f).toInt()
        val scanTop = (frame.height * 0.07f).toInt()
        val scanBottom = (frame.height * 0.80f).toInt()
        val step = (frame.width / 110).coerceIn(8, 22)

        val rawHits = mutableListOf<NormPoint>()
        var y = scanTop
        while (y < scanBottom) {
            val ny = y.toFloat() / frame.height
            var x = scanLeft
            while (x < scanRight) {
                val nx = x.toFloat() / frame.width
                // Exclude top-left XP/profile badge and top-right resource bars
                val inTopHud = (nx < 0.25f && ny < 0.22f) || (nx > 0.72f && ny < 0.26f)
                if (!inTopHud) {
                    Color.colorToHSV(frame.getPixel(x, y), hsv)
                    val h = hsv[0]
                    val s = hsv[1]
                    val v = hsv[2]
                    val isGoldCoin = h in 40f..58f && s >= 0.65f && v >= 0.78f
                    val isElixirDrop = h in 285f..330f && s >= 0.58f && v >= 0.62f
                    val isGemMineCrystal = h in 78f..155f && s >= 0.48f && v >= 0.62f
                    if (isGoldCoin || isElixirDrop || isGemMineCrystal) {
                        // Confirm nearby bright bubble ring pixel (characteristic white/cream outline of CoC collector icon)
                        if (hasBrightBubbleHalo(frame, x, y, step)) {
                            rawHits.add(NormPoint(nx, ny))
                        }
                    }
                }
                x += step
            }
            y += step
        }

        // Cluster nearby hits within 5.5% screen distance so each collector is tapped once
        val clustered = mutableListOf<NormPoint>()
        for (hit in rawHits) {
            val existsNearby = clustered.any { existing ->
                hypot((existing.x - hit.x).toDouble(), (existing.y - hit.y).toDouble()) < 0.055
            }
            if (!existsNearby) {
                clustered.add(hit)
                if (clustered.size >= maxPoints) break
            }
        }
        return clustered
    }

    /**
     * Reliably distinguishes Builder Base ("Căn cứ Thợ xây") from Home Village ("Làng Chính") in <1ms:
     * 1. Builder Base has nocturnal blue-teal grass (HSV H 135..200) vs Home Village's sunny yellow-green (H 62..118).
     * 2. Builder Base has ONLY 2 resource bars above Gems, so the green "+" Gem icon sits at row 3 (y ~ 0.17..0.22),
     *    whereas Home Village has Dark Elixir at row 3 and Gems down at row 4 (y ~ 0.24..0.29)!
     */
    fun isBuilderBaseVillage(frame: Bitmap): Boolean {
        if (frame.isRecycled || frame.width < 200 || frame.height < 120) return false
        val hsv = FloatArray(3)

        // Check 1: Green "+" Gem button at Row 3 (x 0.805..0.850, y 0.165..0.215)
        var row3GreenVotes = 0
        val gxStart = (frame.width * 0.805f).toInt()
        val gxEnd = (frame.width * 0.850f).toInt()
        val gyStart = (frame.height * 0.165f).toInt()
        val gyEnd = (frame.height * 0.215f).toInt()
        for (r in 0 until 6) {
            val py = (gyStart + (gyEnd - gyStart) * (r + 0.5f) / 6f).toInt().coerceIn(0, frame.height - 1)
            for (c in 0 until 8) {
                val px = (gxStart + (gxEnd - gxStart) * (c + 0.5f) / 8f).toInt().coerceIn(0, frame.width - 1)
                Color.colorToHSV(frame.getPixel(px, py), hsv)
                if (hsv[0] in 82f..150f && hsv[1] >= 0.48f && hsv[2] >= 0.45f) {
                    row3GreenVotes++
                }
            }
        }
        val hasRow3GemPlus = row3GreenVotes >= 8

        // Check 2: Nocturnal blue-teal grass/forest vs daytime sunny yellow-green grass
        var tealNightVotes = 0
        var sunnyDayVotes = 0
        val cols = 16
        val rows = 10
        for (r in 0 until rows) {
            val ny = 0.22f + 0.56f * (r + 0.5f) / rows
            val py = (ny * frame.height).toInt().coerceIn(0, frame.height - 1)
            for (c in 0 until cols) {
                val nx = 0.16f + 0.66f * (c + 0.5f) / cols
                val px = (nx * frame.width).toInt().coerceIn(0, frame.width - 1)
                Color.colorToHSV(frame.getPixel(px, py), hsv)
                val h = hsv[0]; val s = hsv[1]; val v = hsv[2]
                if (s >= 0.22f && v in 0.16f..0.88f) {
                    when {
                        h in 132f..205f && v <= 0.66f -> tealNightVotes++
                        h in 64f..114f && v >= 0.46f -> sunnyDayVotes++
                    }
                }
            }
        }
        // Requiring Row-3 green "+" Gem button ensures we distinguish Builder Base VILLAGE from BOTH:
        // - Home Village (which has Dark Elixir at Row 3, Gems at Row 4)
        // - Active Builder Base Battle (which hides the top-right Gem bar completely!)
        return hasRow3GemPlus && tealNightVotes >= 6 && tealNightVotes >= sunnyDayVotes
    }

    /**
     * Dynamically locates the Master Builder's Boat (red-and-white striped sail sitting on deep
     * ocean blue water) at ANY zoom level or aspect ratio:
     * - [isReturnBoat] = false: southwest Home Village shore (x 0.12..0.44, y 0.34..0.80)
     * - [isReturnBoat] = true: northeast Builder Base dock (x 0.52..0.86, y 0.18..0.62)
     */
    fun findBuilderBoatPoint(frame: Bitmap, isReturnBoat: Boolean): NormPoint? {
        if (frame.isRecycled || frame.width < 200 || frame.height < 120) return null
        val hsv = FloatArray(3)
        val xMin = if (isReturnBoat) (frame.width * 0.52f).toInt() else (frame.width * 0.14f).toInt()
        val xMax = if (isReturnBoat) (frame.width * 0.86f).toInt() else (frame.width * 0.42f).toInt()
        val yMin = if (isReturnBoat) (frame.height * 0.18f).toInt() else (frame.height * 0.34f).toInt()
        val yMax = if (isReturnBoat) (frame.height * 0.62f).toInt() else (frame.height * 0.78f).toInt()
        val step = (frame.width / 180).coerceIn(6, 16)

        val sailHits = mutableListOf<Pair<Int, Int>>()
        var y = yMin
        while (y < yMax) {
            var x = xMin
            while (x < xMax) {
                Color.colorToHSV(frame.getPixel(x, y), hsv)
                val h = hsv[0]; val s = hsv[1]; val v = hsv[2]
                // Crimson red sail stripe (strictly H <= 11 or >= 348 to reject orange Clan Capital balloons!)
                val isCrimsonSail = (h <= 11f || h >= 348f) && s >= 0.52f && v >= 0.45f
                if (isCrimsonSail && hasAdjacentWhiteStripeAndOcean(frame, x, y, step)) {
                    sailHits.add(x to y)
                }
                x += step
            }
            y += step
        }
        if (sailHits.size < 2) return null

        val radius = frame.width * 0.045
        var bestCluster: List<Pair<Int, Int>> = emptyList()
        for (pt in sailHits) {
            val cluster = sailHits.filter { o ->
                hypot((o.first - pt.first).toDouble(), (o.second - pt.second).toDouble()) <= radius
            }
            if (cluster.size > bestCluster.size) bestCluster = cluster
        }
        if (bestCluster.size < 2) return null

        val avgX = bestCluster.map { it.first }.average().toFloat() / frame.width
        val avgY = (bestCluster.map { it.second }.average().toFloat() / frame.height + 0.015f).coerceIn(0.15f, 0.84f)
        return NormPoint(avgX.coerceIn(0.12f, 0.88f), avgY)
    }

    private fun hasAdjacentWhiteStripeAndOcean(frame: Bitmap, cx: Int, cy: Int, step: Int): Boolean {
        val hsv = FloatArray(3)
        var hasWhite = false
        var oceanVotes = 0

        // Check close neighbors for pure white vertical sail stripe
        val nearR = (step * 1.6f).toInt().coerceAtLeast(6)
        val nearOffsets = arrayOf(
            intArrayOf(-nearR, 0), intArrayOf(nearR, 0),
            intArrayOf(-nearR / 2, 0), intArrayOf(nearR / 2, 0),
            intArrayOf(0, -nearR), intArrayOf(0, nearR),
        )
        for (o in nearOffsets) {
            val px = (cx + o[0]).coerceIn(0, frame.width - 1)
            val py = (cy + o[1]).coerceIn(0, frame.height - 1)
            Color.colorToHSV(frame.getPixel(px, py), hsv)
            if (hsv[1] <= 0.24f && hsv[2] >= 0.72f) {
                hasWhite = true
                break
            }
        }
        if (!hasWhite) return false

        // Check surrounding ring (~4% screen width away) for deep ocean blue water
        val oceanR = (frame.width * 0.045f).toInt().coerceAtLeast(36)
        val oceanOffsets = arrayOf(
            intArrayOf(-oceanR, 0), intArrayOf(oceanR, 0),
            intArrayOf(0, -oceanR), intArrayOf(0, oceanR),
            intArrayOf(-oceanR, oceanR), intArrayOf(oceanR, -oceanR),
        )
        for (o in oceanOffsets) {
            val px = (cx + o[0]).coerceIn(0, frame.width - 1)
            val py = (cy + o[1]).coerceIn(0, frame.height - 1)
            Color.colorToHSV(frame.getPixel(px, py), hsv)
            if (hsv[0] in 182f..226f && hsv[1] >= 0.30f && hsv[2] in 0.16f..0.72f) {
                oceanVotes++
            }
        }
        return oceanVotes >= 2
    }

    /**
     * Scans the outer playable grass perimeter of a zoomed-out village for respawnable obstacles
     * (trees, bushes, fallen trunks, mushrooms, small stones) contrasting against flat grass.
     * Always excludes HUD edges and dense outer forest trees outside the village border.
     */
    fun findClearableObstaclePoints(
        frame: Bitmap,
        maxPoints: Int = 10,
        allowInnerBand: Boolean = false,
    ): List<NormPoint> {
        if (frame.isRecycled || frame.width < 200 || frame.height < 120) return emptyList()

        val hsv = FloatArray(3)
        val scanLeft = (frame.width * 0.14f).toInt()
        val scanRight = (frame.width * 0.86f).toInt()
        val scanTop = (frame.height * 0.08f).toInt()
        val scanBottom = (frame.height * 0.80f).toInt()
        val step = (frame.width / 110).coerceIn(10, 22)

        val minDiamond = if (allowInnerBand) 0.36f else 0.50f
        val candidates = mutableListOf<NormPoint>()
        var y = scanTop
        while (y < scanBottom) {
            val ny = y.toFloat() / frame.height
            var x = scanLeft
            while (x < scanRight) {
                val nx = x.toFloat() / frame.width
                // Focus strictly on the outer diamond grass band around the village (where obstacles spawn!)
                val diamondDist = abs(nx - 0.50f) / 0.35f + abs(ny - 0.45f) / 0.39f
                val inOuterGrassBand = diamondDist in minDiamond..1.08f
                val inHudCorner = (nx < 0.24f && ny < 0.24f) ||
                    (nx > 0.72f && ny < 0.26f) ||
                    (nx < 0.22f && ny > 0.70f) ||
                    (nx > 0.76f && ny > 0.66f)
                if (inOuterGrassBand && !inHudCorner) {
                    Color.colorToHSV(frame.getPixel(x, y), hsv)
                    val h = hsv[0]
                    val s = hsv[1]
                    val v = hsv[2]
                    // Warm wooden trunks / red-brown mushrooms, dense dark pine/bush foliage, or smooth gray stones on grass
                    val isTrunkOrMushroom = (h in 12f..42f && s in 0.32f..0.85f && v in 0.22f..0.72f)
                    val isDarkFoliage = (h in 78f..138f && s in 0.42f..0.88f && v in 0.14f..0.44f)
                    val isSmallStone = (s in 0.04f..0.24f && v in 0.40f..0.68f)
                    if ((isTrunkOrMushroom || isDarkFoliage || isSmallStone) && isSurroundedByVillageGrass(frame, x, y, step * 2)) {
                        candidates.add(NormPoint(nx, ny))
                    }
                }
                x += step
            }
            y += step
        }

        val clustered = mutableListOf<NormPoint>()
        for (hit in candidates) {
            val nearExisting = clustered.any { existing ->
                hypot((existing.x - hit.x).toDouble(), (existing.y - hit.y).toDouble()) < 0.058
            }
            if (!nearExisting) {
                clustered.add(hit)
                if (clustered.size >= maxPoints) break
            }
        }
        return clustered
    }

    private fun isSurroundedByVillageGrass(frame: Bitmap, cx: Int, cy: Int, radius: Int): Boolean {
        val offsets = arrayOf(
            intArrayOf(-radius, 0),
            intArrayOf(radius, 0),
            intArrayOf(0, -radius),
            intArrayOf(0, radius),
        )
        val hsv = FloatArray(3)
        var grassNeighbors = 0
        for (o in offsets) {
            val px = (cx + o[0]).coerceIn(0, frame.width - 1)
            val py = (cy + o[1]).coerceIn(0, frame.height - 1)
            Color.colorToHSV(frame.getPixel(px, py), hsv)
            val isHomeDayGrass = hsv[0] in 68f..125f && hsv[1] in 0.28f..0.72f && hsv[2] in 0.44f..0.82f
            val isBuilderNightGrass = hsv[0] in 132f..205f && hsv[1] in 0.22f..0.76f && hsv[2] in 0.16f..0.68f
            if (isHomeDayGrass || isBuilderNightGrass) {
                grassNeighbors++
            }
        }
        return grassNeighbors >= 2
    }

    private fun hasBrightBubbleHalo(frame: Bitmap, cx: Int, cy: Int, radius: Int): Boolean {
        val offsets = arrayOf(
            intArrayOf(0, -radius),
            intArrayOf(radius, 0),
            intArrayOf(0, radius),
            intArrayOf(-radius, 0),
        )
        val hsv = FloatArray(3)
        var brightRingHits = 0
        for (o in offsets) {
            val px = (cx + o[0]).coerceIn(0, frame.width - 1)
            val py = (cy + o[1]).coerceIn(0, frame.height - 1)
            Color.colorToHSV(frame.getPixel(px, py), hsv)
            if (hsv[2] >= 0.80f && hsv[1] <= 0.25f) {
                brightRingHits++
            }
        }
        return brightRingHits >= 2
    }

    /**
     * Dynamically locates Clash of Clans's bright crimson square close "X" button in the upper-right
     * area across Profile (x~0.806), Events (x~0.766), Season Pass (x~0.923), and Builder Sidebar (x~0.940).
     */
    fun findRedCloseButton(frame: Bitmap): NormPoint? {
        if (frame.isRecycled || frame.width < 120 || frame.height < 80) return null
        val hsv = FloatArray(3)
        val left = (frame.width * 0.72f).toInt()
        val right = (frame.width * 0.97f).toInt()
        val top = (frame.height * 0.02f).toInt()
        val bottom = (frame.height * 0.16f).toInt()
        val step = (frame.width / 160).coerceIn(6, 16)

        val redHits = mutableListOf<Pair<Int, Int>>()
        var y = top
        while (y < bottom) {
            var x = left
            while (x < right) {
                Color.colorToHSV(frame.getPixel(x, y), hsv)
                val h = hsv[0]
                val s = hsv[1]
                val v = hsv[2]
                if ((h <= 10f || h >= 350f) && s >= 0.68f && v >= 0.68f) {
                    redHits.add(x to y)
                }
                x += step
            }
            y += step
        }
        if (redHits.size < 4) return null

        val radius = frame.width * 0.028
        var bestCluster: List<Pair<Int, Int>> = emptyList()
        for (pt in redHits) {
            val neighbors = redHits.filter { other ->
                hypot((other.first - pt.first).toDouble(), (other.second - pt.second).toDouble()) <= radius
            }
            if (neighbors.size > bestCluster.size) {
                bestCluster = neighbors
            }
        }
        if (bestCluster.size < 4) return null
        val cx = bestCluster.map { it.first }.average().toFloat() / frame.width
        val cy = bestCluster.map { it.second }.average().toFloat() / frame.height
        return NormPoint(cx.coerceIn(0.72f, 0.96f), cy.coerceIn(0.03f, 0.15f))
    }

    /**
     * Inspects a bottom-dock battle card's header strip and icon body to distinguish:
     * - Sky-Blue Troop cards (H 192..242)
     * - Purple / Violet Spell cards (H 252..330) + inner potion hue (Heal yellow / Rage magenta / Jump green vs Lightning/Freeze cyan)
     */
    fun inspectBattleCardColors(frame: Bitmap, cardCenter: NormPoint): CardHeaderColorStats {
        if (frame.isRecycled || frame.width < 120 || frame.height < 80) {
            return CardHeaderColorStats()
        }
        val hsv = FloatArray(3)
        var blueHeader = 0
        var purpleHeader = 0
        var goldHeader = 0
        var highSatHeroHeader = 0
        var yellowPotion = 0
        var magentaPotion = 0
        var cyanPotion = 0
        var greenPotion = 0

        // 1. Sample strictly the clean top header strip (y = 0.824..0.856) where CoC draws:
        //    - Sky-blue header for Troops (HSV H ≈ 205..220, measured 210.2°, ~55/84 votes)
        //    - Indigo-violet header for Spells (HSV H ≈ 244..290, measured 251.4°, ~50/84 purple, 0 gold)
        //    - Hero portrait top (e.g. Barbarian King: ~45/84 gold crown/face + ~27 purple bg)
        //    - Bright cyan header for Clan Castle (HSV H ≈ 184..194, measured 188.1°)
        val headerRect = NormRect(
            left = (cardCenter.x - 0.025f).coerceIn(0.01f, 0.95f),
            top = 0.818f,
            right = (cardCenter.x + 0.025f).coerceIn(0.05f, 0.99f),
            bottom = 0.856f,
        ).normalized()

        val hLeft = (headerRect.left * frame.width).toInt().coerceIn(0, frame.width - 1)
        val hRight = (headerRect.right * frame.width).toInt().coerceIn(hLeft + 1, frame.width)
        val hTop = (headerRect.top * frame.height).toInt().coerceIn(0, frame.height - 1)
        val hBot = (headerRect.bottom * frame.height).toInt().coerceIn(hTop + 1, frame.height)

        for (r in 0 until 7) {
            val y = (hTop + (hBot - hTop) * (r + 0.5f) / 7f).toInt().coerceIn(0, frame.height - 1)
            for (c in 0 until 12) {
                val x = (hLeft + (hRight - hLeft) * (c + 0.5f) / 12f).toInt().coerceIn(0, frame.width - 1)
                Color.colorToHSV(frame.getPixel(x, y), hsv)
                val h = hsv[0]; val s = hsv[1]; val v = hsv[2]
                if (s >= 0.34f && v >= 0.28f) {
                    if (h in 210f..285f && s >= 0.76f && v >= 0.40f) {
                        highSatHeroHeader++
                    }
                    when {
                        h in 196f..228f -> blueHeader++
                        h in 236f..322f -> purpleHeader++
                        h in 18f..65f -> goldHeader++
                    }
                }
            }
        }

        // 2. Sample center potion artwork (y = 0.870..0.958) to classify Heal (yellow ~36°),
        //    Rage (magenta ~280..332°), Jump (green ~82..145°) vs Lightning/Freeze (cyan ~172..226°)
        val bodyTop = (0.870f * frame.height).toInt().coerceIn(0, frame.height - 1)
        val bodyBot = (0.958f * frame.height).toInt().coerceIn(bodyTop + 1, frame.height)
        val cLeft = ((cardCenter.x - 0.017f).coerceIn(0.01f, 0.96f) * frame.width).toInt().coerceIn(0, frame.width - 1)
        val cRight = ((cardCenter.x + 0.017f).coerceIn(0.04f, 0.99f) * frame.width).toInt().coerceIn(cLeft + 1, frame.width)
        for (r in 0 until 7) {
            val y = (bodyTop + (bodyBot - bodyTop) * (r + 0.5f) / 7f).toInt().coerceIn(0, frame.height - 1)
            for (c in 0 until 7) {
                val x = (cLeft + (cRight - cLeft) * (c + 0.5f) / 7f).toInt().coerceIn(0, frame.width - 1)
                Color.colorToHSV(frame.getPixel(x, y), hsv)
                val h = hsv[0]; val s = hsv[1]; val v = hsv[2]
                if (s >= 0.40f && v >= 0.38f) {
                    when {
                        h in 28f..66f -> yellowPotion++
                        h in 276f..334f -> magentaPotion++
                        h in 82f..145f -> greenPotion++
                        h in 172f..226f -> cyanPotion++
                    }
                }
            }
        }

        return CardHeaderColorStats(
            blueTroopVotes = blueHeader,
            purpleSpellVotes = purpleHeader,
            goldHeaderVotes = goldHeader,
            highSatHeroVotes = highSatHeroHeader,
            yellowHealVotes = yellowPotion,
            magentaRageVotes = magentaPotion,
            cyanOffensiveVotes = cyanPotion,
            greenJumpVotes = greenPotion,
        )
    }

    /**
     * Ultra-fast (<0.1ms) check verifying whether the battle dock slot at [cardCenter] is STILL an
     * active un-deployed sky-blue Troop card (false the instant it hits x0 gray, or on any Spell/Hero!).
     */
    fun isSkyBlueTroopCard(frame: Bitmap, cardCenter: NormPoint): Boolean {
        val stats = inspectBattleCardColors(frame, cardCenter)
        return stats.blueTroopVotes >= 8 && stats.purpleSpellVotes < 6
    }

    /**
     * Scans a live zoomed-out Clash of Clans battle frame in ~5ms to measure the enemy village's true
     * building centroid, tight bounding box, and densest interior defense/building clusters so:
     * - Spells hit directly inside the enemy village on buildings & troops (NEVER on empty outer grass!)
     * - Troops hug the actual outer grass perimeter around the enemy base (NEVER lost in outer trees!)
     */
    fun analyzeBattleField(
        frame: Bitmap,
        calibration: CalibrationProfile,
    ): BattleFieldLayout {
        val fallbackCenter = NormPoint(
            x = ((calibration.deployLeft.x + calibration.deployRight.x) * 0.5f).coerceIn(0.42f, 0.58f),
            y = ((calibration.deployTop.y + calibration.deployBottom.y) * 0.5f).coerceIn(0.36f, 0.50f),
        )
        val fallbackBounds = NormRect(
            left = (fallbackCenter.x - 0.18f).coerceIn(0.24f, 0.42f),
            top = (fallbackCenter.y - 0.16f).coerceIn(0.18f, 0.34f),
            right = (fallbackCenter.x + 0.18f).coerceIn(0.58f, 0.76f),
            bottom = (fallbackCenter.y + 0.16f).coerceIn(0.52f, 0.68f),
        ).normalized()

        if (frame.isRecycled || frame.width < 200 || frame.height < 120) {
            return BattleFieldLayout(
                baseCenter = fallbackCenter,
                baseBounds = fallbackBounds,
                coreClusters = defaultCoreClusters(fallbackCenter, fallbackBounds),
                hasDetectedBuildings = false,
            )
        }

        // Playable interior scan window (safely inside forest edges & clear of all HUD overlays)
        val scanLeft = (calibration.deployLeft.x + 0.04f).coerceIn(0.18f, 0.30f)
        val scanRight = (calibration.deployRight.x - 0.04f).coerceIn(0.70f, 0.82f)
        val scanTop = 0.15f
        val scanBottom = 0.70f

        val cols = 40
        val rows = 24
        val grid = Array(rows) { BooleanArray(cols) }
        val hsv = FloatArray(3)
        var buildingCells = 0
        var sumX = 0f
        var sumY = 0f
        var minBx = 1f
        var maxBx = 0f
        var minBy = 1f
        var maxBy = 0f

        for (r in 0 until rows) {
            val ny = scanTop + (scanBottom - scanTop) * (r + 0.5f) / rows
            val py = (ny * frame.height).toInt().coerceIn(0, frame.height - 1)
            for (c in 0 until cols) {
                val nx = scanLeft + (scanRight - scanLeft) * (c + 0.5f) / cols
                // Exclude top-left enemy loot text area
                if (nx < 0.26f && ny < 0.33f) continue
                val px = (nx * frame.width).toInt().coerceIn(0, frame.width - 1)
                Color.colorToHSV(frame.getPixel(px, py), hsv)
                val h = hsv[0]; val s = hsv[1]; val v = hsv[2]
                // Flat CoC village grass has narrow olive-green hue (68..145) & moderate sat/val.
                // Buildings, walls, roofs, cannons, Town Hall, storages, and red borders stand out clearly!
                val isPlainGrass = h in 68f..150f && s in 0.22f..0.72f && v in 0.22f..0.78f
                val isBuildingOrWall = !isPlainGrass && v >= 0.14f
                if (isBuildingOrWall) {
                    grid[r][c] = true
                    buildingCells++
                    sumX += nx
                    sumY += ny
                    if (nx < minBx) minBx = nx
                    if (nx > maxBx) maxBx = nx
                    if (ny < minBy) minBy = ny
                    if (ny > maxBy) maxBy = ny
                }
            }
        }

        if (buildingCells < 18) {
            return BattleFieldLayout(
                baseCenter = fallbackCenter,
                baseBounds = fallbackBounds,
                coreClusters = defaultCoreClusters(fallbackCenter, fallbackBounds),
                hasDetectedBuildings = false,
            )
        }

        val cx = (sumX / buildingCells).coerceIn(0.36f, 0.64f)
        val cy = (sumY / buildingCells).coerceIn(0.28f, 0.56f)
        val center = NormPoint(cx, cy)
        val bounds = NormRect(
            left = minBx.coerceIn(scanLeft, cx - 0.08f),
            top = minBy.coerceIn(scanTop, cy - 0.08f),
            right = maxBx.coerceIn(cx + 0.08f, scanRight),
            bottom = maxBy.coerceIn(cy + 0.08f, scanBottom),
        ).normalized()

        // Rank 3x3 interior windows by building density (weighted slightly toward core) to find best Spell impact zones
        val scored = mutableListOf<Pair<NormPoint, Float>>()
        for (r in 1 until rows - 1) {
            val ny = scanTop + (scanBottom - scanTop) * (r + 0.5f) / rows
            if (ny < bounds.top + 0.02f || ny > bounds.bottom - 0.02f) continue
            for (c in 1 until cols - 1) {
                val nx = scanLeft + (scanRight - scanLeft) * (c + 0.5f) / cols
                if (nx < bounds.left + 0.02f || nx > bounds.right - 0.02f) continue
                var density = 0
                for (dr in -1..1) {
                    for (dc in -1..1) {
                        if (grid[r + dr][c + dc]) density++
                    }
                }
                if (density >= 5) {
                    val distToCore = hypot((nx - cx).toDouble(), (ny - cy).toDouble()).toFloat()
                    val score = density - distToCore * 6.5f
                    scored.add(NormPoint(nx, ny) to score)
                }
            }
        }

        val clusters = mutableListOf<NormPoint>()
        for ((pt, _) in scored.sortedByDescending { it.second }) {
            val farEnough = clusters.none { existing ->
                hypot((existing.x - pt.x).toDouble(), (existing.y - pt.y).toDouble()) < 0.085
            }
            if (farEnough) {
                clusters.add(pt)
                if (clusters.size >= 5) break
            }
        }
        val finalClusters = if (clusters.size >= 2) clusters else defaultCoreClusters(center, bounds)
        return BattleFieldLayout(
            baseCenter = center,
            baseBounds = bounds,
            coreClusters = finalClusters,
            hasDetectedBuildings = true,
        )
    }

    private fun defaultCoreClusters(center: NormPoint, bounds: NormRect): List<NormPoint> {
        val dx = (bounds.width * 0.24f).coerceIn(0.05f, 0.11f)
        val dy = (bounds.height * 0.24f).coerceIn(0.04f, 0.09f)
        return listOf(
            center,
            NormPoint((center.x - dx).coerceIn(0.24f, 0.76f), (center.y - dy).coerceIn(0.20f, 0.64f)),
            NormPoint((center.x + dx).coerceIn(0.24f, 0.76f), (center.y - dy).coerceIn(0.20f, 0.64f)),
            NormPoint((center.x - dx).coerceIn(0.24f, 0.76f), (center.y + dy).coerceIn(0.20f, 0.64f)),
            NormPoint((center.x + dx).coerceIn(0.24f, 0.76f), (center.y + dy).coerceIn(0.20f, 0.64f)),
        )
    }

    /**
     * Verifies whether an OCR text label sits inside a bright Clash of Clans green CTA button
     * (e.g. "Nhận thưởng", "Nhận", "Claim") — strictly rejecting gold/blue/red/gray locked or paid buttons!
     */
    fun isGreenActionButton(frame: Bitmap, textBounds: NormRect): Boolean {
        if (frame.isRecycled || frame.width < 100 || frame.height < 100) return false
        val expanded = NormRect(
            left = (textBounds.left - 0.025f).coerceIn(0f, 0.96f),
            top = (textBounds.top - 0.018f).coerceIn(0f, 0.96f),
            right = (textBounds.right + 0.025f).coerceIn(0.04f, 0.995f),
            bottom = (textBounds.bottom + 0.018f).coerceIn(0.04f, 0.995f),
        ).normalized()

        val startX = (expanded.left * frame.width).toInt().coerceIn(0, frame.width - 1)
        val endX = (expanded.right * frame.width).toInt().coerceIn(startX + 1, frame.width)
        val startY = (expanded.top * frame.height).toInt().coerceIn(0, frame.height - 1)
        val endY = (expanded.bottom * frame.height).toInt().coerceIn(startY + 1, frame.height)

        val hsv = FloatArray(3)
        var greenVotes = 0
        var total = 0
        val cols = 12
        val rows = 6

        for (r in 0 until rows) {
            val py = (startY + ((endY - startY) * (r + 0.5f) / rows)).toInt().coerceIn(0, frame.height - 1)
            for (c in 0 until cols) {
                val px = (startX + ((endX - startX) * (c + 0.5f) / cols)).toInt().coerceIn(0, frame.width - 1)
                Color.colorToHSV(frame.getPixel(px, py), hsv)
                val h = hsv[0]
                val s = hsv[1]
                val v = hsv[2]
                total++
                if (h in 78f..145f && s >= 0.45f && v >= 0.45f) {
                    greenVotes++
                }
            }
        }
        return total > 0 && (greenVotes.toFloat() / total) >= 0.24f
    }

    /**
     * Checks whether a HUD icon region displays Clash of Clans's vivid crimson notification badge
     * (e.g. claimable Achievement count on top-left Profile or claimable Season Challenge count "31").
     */
    fun hasRedNotificationBadge(frame: Bitmap, rect: NormRect): Boolean {
        if (frame.isRecycled || frame.width < 100 || frame.height < 100) return false
        val norm = rect.normalized()
        val startX = (norm.left * frame.width).toInt().coerceIn(0, frame.width - 1)
        val endX = (norm.right * frame.width).toInt().coerceIn(startX + 1, frame.width)
        val startY = (norm.top * frame.height).toInt().coerceIn(0, frame.height - 1)
        val endY = (norm.bottom * frame.height).toInt().coerceIn(startY + 1, frame.height)

        val hsv = FloatArray(3)
        var redVotes = 0
        val cols = 14
        val rows = 10
        for (r in 0 until rows) {
            val py = (startY + ((endY - startY) * (r + 0.5f) / rows)).toInt().coerceIn(0, frame.height - 1)
            for (c in 0 until cols) {
                val px = (startX + ((endX - startX) * (c + 0.5f) / cols)).toInt().coerceIn(0, frame.width - 1)
                Color.colorToHSV(frame.getPixel(px, py), hsv)
                val h = hsv[0]
                val s = hsv[1]
                val v = hsv[2]
                if ((h <= 12f || h >= 348f) && s >= 0.68f && v >= 0.62f) {
                    redVotes++
                }
            }
        }
        return redVotes >= 5
    }

    /**
     * Scans the zoomed-out Home Village grass for candidate Gem Box ("Hộp Ngọc", +25 Gems) locations
     * characterized by vivid glowing emerald-cyan crystal pixels adjacent to golden chest trim.
     * Callers MUST still verify OCR says "Hộp Ngọc" / "Gem Box" after tapping before removing!
     */
    fun findGemBoxPoints(frame: Bitmap, maxPoints: Int = 4): List<NormPoint> {
        if (frame.isRecycled || frame.width < 200 || frame.height < 120) return emptyList()

        val hsv = FloatArray(3)
        val scanLeft = (frame.width * 0.16f).toInt()
        val scanRight = (frame.width * 0.84f).toInt()
        val scanTop = (frame.height * 0.15f).toInt()
        val scanBottom = (frame.height * 0.78f).toInt()
        val step = (frame.width / 130).coerceIn(7, 18)

        val rawHits = mutableListOf<NormPoint>()
        var y = scanTop
        while (y < scanBottom) {
            var x = scanLeft
            while (x < scanRight) {
                Color.colorToHSV(frame.getPixel(x, y), hsv)
                val h = hsv[0]
                val s = hsv[1]
                val v = hsv[2]
                // Glowing emerald-cyan Gem Box crystal (much bluer & more saturated than dull olive village grass)
                if (h in 122f..166f && s >= 0.68f && v >= 0.62f) {
                    if (hasNearbyGoldTrim(frame, x, y, step * 2)) {
                        rawHits.add(NormPoint(x.toFloat() / frame.width, y.toFloat() / frame.height))
                    }
                }
                x += step
            }
            y += step
        }

        val clustered = mutableListOf<NormPoint>()
        for (hit in rawHits) {
            val existsNearby = clustered.any { existing ->
                hypot((existing.x - hit.x).toDouble(), (existing.y - hit.y).toDouble()) < 0.065
            }
            if (!existsNearby) {
                clustered.add(hit)
                if (clustered.size >= maxPoints) break
            }
        }
        return clustered
    }

    private fun hasNearbyGoldTrim(frame: Bitmap, cx: Int, cy: Int, radius: Int): Boolean {
        val offsets = arrayOf(
            intArrayOf(0, radius),
            intArrayOf(-radius, radius / 2),
            intArrayOf(radius, radius / 2),
            intArrayOf(-radius, 0),
            intArrayOf(radius, 0),
            intArrayOf(0, -radius),
        )
        val hsv = FloatArray(3)
        var goldHits = 0
        for (o in offsets) {
            val px = (cx + o[0]).coerceIn(0, frame.width - 1)
            val py = (cy + o[1]).coerceIn(0, frame.height - 1)
            Color.colorToHSV(frame.getPixel(px, py), hsv)
            if (hsv[0] in 32f..58f && hsv[1] >= 0.55f && hsv[2] >= 0.62f) {
                goldHits++
            }
        }
        return goldHits >= 1
    }

    /**
     * Downscaled grayscale Normalized Cross-Correlation (NCC) template matching.
     * Useful when matching custom saved UI templates.
     */
    fun matchTemplateNcc(
        haystack: Bitmap,
        needle: Bitmap,
        searchRect: NormRect = NormRect(0f, 0f, 1f, 1f),
        downscale: Int = 2,
        stride: Int = 2,
    ): Pair<NormPoint, Float>? {
        val scale = downscale.coerceAtLeast(1)
        val hs = Bitmap.createScaledBitmap(
            haystack,
            (haystack.width / scale).coerceAtLeast(16),
            (haystack.height / scale).coerceAtLeast(16),
            true,
        )
        val ns = Bitmap.createScaledBitmap(
            needle,
            (needle.width / scale).coerceAtLeast(4),
            (needle.height / scale).coerceAtLeast(4),
            true,
        )
        try {
            if (ns.width >= hs.width || ns.height >= hs.height) return null
            val hGray = toGrayscale(hs)
            val nGray = toGrayscale(ns)

            val nCount = nGray.size
            val nMean = nGray.average().toFloat()
            var nVar = 0f
            for (v in nGray) {
                val d = v - nMean
                nVar += d * d
            }
            if (nVar < 1e-3f) return null

            val norm = searchRect.normalized()
            val minX = (norm.left * hs.width).toInt().coerceIn(0, hs.width - ns.width)
            val maxX = ((norm.right * hs.width).toInt() - ns.width).coerceIn(minX, hs.width - ns.width)
            val minY = (norm.top * hs.height).toInt().coerceIn(0, hs.height - ns.height)
            val maxY = ((norm.bottom * hs.height).toInt() - ns.height).coerceIn(minY, hs.height - ns.height)

            var bestScore = -1f
            var bestX = minX
            var bestY = minY

            var y = minY
            while (y <= maxY) {
                var x = minX
                while (x <= maxX) {
                    var sumH = 0f
                    for (ny in 0 until ns.height) {
                        val hRow = (y + ny) * hs.width + x
                        for (nx in 0 until ns.width) {
                            sumH += hGray[hRow + nx]
                        }
                    }
                    val hMean = sumH / nCount
                    var cov = 0f
                    var hVar = 0f
                    for (ny in 0 until ns.height) {
                        val hRow = (y + ny) * hs.width + x
                        val nRow = ny * ns.width
                        for (nx in 0 until ns.width) {
                            val dh = hGray[hRow + nx] - hMean
                            val dn = nGray[nRow + nx] - nMean
                            cov += dh * dn
                            hVar += dh * dh
                        }
                    }
                    val denom = sqrt(hVar * nVar)
                    val score = if (denom > 1e-3f) cov / denom else 0f
                    if (score > bestScore) {
                        bestScore = score
                        bestX = x
                        bestY = y
                    }
                    x += stride
                }
                y += stride
            }

            val cx = (bestX + ns.width * 0.5f) / hs.width.toFloat()
            val cy = (bestY + ns.height * 0.5f) / hs.height.toFloat()
            return NormPoint(cx, cy) to bestScore
        } finally {
            hs.recycle()
            ns.recycle()
        }
    }

    private fun toGrayscale(bitmap: Bitmap): FloatArray {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val out = FloatArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            out[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }
        return out
    }

    private data class RegionHsvStats(
        val whiteCloudRatio: Float,
        val darkRatio: Float,
        val colorfulRatio: Float,
        val avgSaturation: Float,
    )

    private fun sampleRegionHsv(
        frame: Bitmap,
        rect: NormRect,
        gridCols: Int,
        gridRows: Int,
    ): RegionHsvStats {
        val norm = rect.normalized()
        val left = (norm.left * frame.width).toInt().coerceIn(0, frame.width - 1)
        val right = (norm.right * frame.width).toInt().coerceIn(left + 1, frame.width)
        val top = (norm.top * frame.height).toInt().coerceIn(0, frame.height - 1)
        val bottom = (norm.bottom * frame.height).toInt().coerceIn(top + 1, frame.height)

        val hsv = FloatArray(3)
        var total = 0
        var whiteClouds = 0
        var dark = 0
        var colorful = 0
        var satSum = 0f

        for (r in 0 until gridRows) {
            val py = (top + ((bottom - top) * (r + 0.5f) / gridRows)).toInt().coerceIn(0, frame.height - 1)
            for (c in 0 until gridCols) {
                val px = (left + ((right - left) * (c + 0.5f) / gridCols)).toInt().coerceIn(0, frame.width - 1)
                Color.colorToHSV(frame.getPixel(px, py), hsv)
                val s = hsv[1]
                val v = hsv[2]
                total++
                satSum += s
                if (v >= 0.89f && s <= 0.13f) whiteClouds++
                if (v <= 0.10f) dark++
                if (s >= 0.30f && v >= 0.28f) colorful++
            }
        }
        if (total == 0) return RegionHsvStats(0f, 0f, 0f, 0f)
        return RegionHsvStats(
            whiteCloudRatio = whiteClouds.toFloat() / total,
            darkRatio = dark.toFloat() / total,
            colorfulRatio = colorful.toFloat() / total,
            avgSaturation = satSum / total,
        )
    }

    /**
     * Quick perceptual difference score (0..1) between two frames inside a region
     * to detect whether a battle or dialog is frozen/unchanged.
     */
    fun frameDifference(a: Bitmap, b: Bitmap, rect: NormRect = NormRect(0.15f, 0.15f, 0.85f, 0.85f)): Float {
        if (a.width != b.width || a.height != b.height || a.isRecycled || b.isRecycled) return 1f
        val norm = rect.normalized()
        val left = (norm.left * a.width).toInt().coerceIn(0, a.width - 1)
        val right = (norm.right * a.width).toInt().coerceIn(left + 1, a.width)
        val top = (norm.top * a.height).toInt().coerceIn(0, a.height - 1)
        val bottom = (norm.bottom * a.height).toInt().coerceIn(top + 1, a.height)

        var diffSum = 0f
        var samples = 0
        for (r in 0 until 8) {
            val y = (top + (bottom - top) * (r + 0.5f) / 8f).toInt().coerceIn(0, a.height - 1)
            for (c in 0 until 12) {
                val x = (left + (right - left) * (c + 0.5f) / 12f).toInt().coerceIn(0, a.width - 1)
                val pa = a.getPixel(x, y)
                val pb = b.getPixel(x, y)
                val dr = abs(((pa shr 16) and 0xFF) - ((pb shr 16) and 0xFF))
                val dg = abs(((pa shr 8) and 0xFF) - ((pb shr 8) and 0xFF))
                val db = abs((pa and 0xFF) - (pb and 0xFF))
                diffSum += (dr + dg + db) / (3f * 255f)
                samples++
            }
        }
        return if (samples == 0) 1f else diffSum / samples
    }
}
