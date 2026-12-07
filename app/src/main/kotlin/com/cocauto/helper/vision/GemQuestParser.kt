package com.cocauto.helper.vision

import com.cocauto.helper.model.GemQuestActionType
import com.cocauto.helper.model.GemQuestItem
import com.cocauto.helper.model.GemQuestSource
import kotlin.math.abs

/**
 * Pure-Kotlin OCR parser that extracts structured Clash of Clans Achievements & Season Challenges
 * (title, description, progress current/target, Gem reward, and actionable category) from on-screen
 * ML Kit OCR text lines across both Vietnamese and English game UIs.
 */
object GemQuestParser {

    private val progressRegex = Regex("""^([0-9OoIl|][0-9OoIl|\s.,]{0,12})\s*/\s*([0-9OoIl|][0-9OoIl|\s.,]{0,12})$""")
    private val inlineProgressRegex = Regex("""([0-9][0-9\s.,]{0,10})\s*/\s*([0-9][0-9\s.,]{0,10})""")

    /**
     * Parses a fraction like "73/75", "154 / 250", "1 250/2 500", "15.000/100.000" into (current, target).
     * Rejects non-quest fractions (e.g., 0 target, absurd ratios).
     */
    fun parseProgressFraction(raw: String): Pair<Long, Long>? {
        val trimmed = raw.trim()
        if (trimmed.isBlank() || trimmed.contains(":") || trimmed.contains("%")) return null
        val match = progressRegex.matchEntire(trimmed)
            ?: (if (trimmed.length <= 24) inlineProgressRegex.find(trimmed) else null)
            ?: return null

        val cur = parseDigitsStrict(match.groupValues[1]) ?: return null
        val target = parseDigitsStrict(match.groupValues[2]) ?: return null
        if (target <= 0L || target > 2_000_000_000L) return null
        if (cur < 0L || cur > target * 2L) return null
        return cur to target
    }

    /**
     * Parses visible quest/achievement rows from a single OCR capture of either:
     * - Player Profile -> Thành tích (Làng Chính / Căn cứ Thợ xây)
     * - Season Challenges -> Thử thách (Daily / Active Challenges)
     */
    fun parseQuestsFromOcrLines(
        lines: List<OcrTextLine>,
        source: GemQuestSource,
        nowMs: Long = System.currentTimeMillis(),
    ): List<GemQuestItem> {
        if (lines.isEmpty()) return emptyList()

        data class RowAnchor(
            val line: OcrTextLine,
            val current: Long,
            val target: Long,
            val claimableNow: Boolean,
        )

        val anchors = mutableListOf<RowAnchor>()
        for (line in lines.sortedBy { it.bounds.centerY }) {
            // Restrict to the scrollable modal list viewport (skip top tabs & bottom margin)
            if (line.bounds.centerY !in 0.19f..0.91f) continue
            // On Achievements, progress bars & Claim buttons sit on the right half (x >= 0.56).
            // On Season Challenges, progress fractions can also sit slightly further left (x >= 0.42).
            val minAnchorX = if (source == GemQuestSource.SEASON_CHALLENGE) 0.42f else 0.56f
            if (line.bounds.centerX < minAnchorX) continue

            val frac = parseProgressFraction(line.text)
            if (frac != null) {
                val dup = anchors.any { abs(it.line.bounds.centerY - line.bounds.centerY) < 0.045f }
                if (!dup) {
                    anchors.add(RowAnchor(line, frac.first, frac.second, claimableNow = frac.first >= frac.second))
                }
                continue
            }

            if (ResourceParser.isClaimRewardButtonText(line.text)) {
                val dup = anchors.any { abs(it.line.bounds.centerY - line.bounds.centerY) < 0.045f }
                if (!dup) {
                    anchors.add(RowAnchor(line, current = 1L, target = 1L, claimableNow = true))
                }
            }
        }

        if (anchors.isEmpty()) return emptyList()

        val parsed = mutableListOf<GemQuestItem>()
        for (anchor in anchors) {
            val ay = anchor.line.bounds.centerY
            val rowLines = lines.filter { other ->
                other !== anchor.line &&
                    (other.bounds.centerY - ay) in -0.068f..0.060f &&
                    other.bounds.centerX in 0.15f..0.88f
            }

            // Skip already-fully-completed rows ("Đã hoàn thành!" / "Completed!")
            val rowCombinedNorm = ResourceParser.normalizeForMatch(rowLines.joinToString(" ") { it.text })
            if (!anchor.claimableNow &&
                (rowCombinedNorm.contains("da hoan thanh") || rowCombinedNorm.contains("completed"))
            ) {
                continue
            }

            // 1. Extract Title & Description from the left-middle text column (x < 0.57)
            val textLines = rowLines
                .filter { line ->
                    line.bounds.centerX < 0.57f &&
                        !isNoiseQuestText(line.text) &&
                        parseProgressFraction(line.text) == null
                }
                .sortedBy { it.bounds.centerY }

            if (textLines.isEmpty()) continue
            val title = cleanQuestText(textLines.first().text)
            if (title.length < 3) continue
            val description = textLines.drop(1)
                .map { cleanQuestText(it.text) }
                .filter { it.isNotBlank() }
                .joinToString(" ")

            // 2. Extract Gem reward: in CoC Achievements, XP is to the LEFT and Gems (5..2000)
            //    is the RIGHTMOST pure integer strictly left of the progress bar / claim button!
            val gemReward = if (source == GemQuestSource.SEASON_CHALLENGE) {
                0
            } else {
                rowLines
                    .filter { other ->
                        other.bounds.centerX in 0.48f..(anchor.line.bounds.left + 0.015f) &&
                            !other.text.contains("/") &&
                            !other.text.contains("%") &&
                            other.text.count { it.isLetter() } <= 2
                    }
                    .sortedByDescending { it.bounds.centerX }
                    .mapNotNull { ResourceParser.parseResourceNumber(it.text) }
                    .firstOrNull { it in 5L..2_000L }
                    ?.toInt() ?: 0
            }

            // 3. Classify actionable category from Title + Description + Source
            val actionType = classifyQuestAction(title, description, source)
            val id = buildStableQuestId(source, title)

            if (parsed.none { it.id == id }) {
                parsed.add(
                    GemQuestItem(
                        id = id,
                        title = title,
                        description = description,
                        source = source,
                        actionType = actionType,
                        currentProgress = anchor.current,
                        targetProgress = anchor.target,
                        gemReward = gemReward,
                        claimableNow = anchor.claimableNow,
                        lastSeenAtMs = nowMs,
                    ),
                )
            }
        }
        return parsed
    }

    /**
     * Classifies a Clash of Clans Achievement or Season Challenge into the exact bot capability
     * that can progress it (or [GemQuestActionType.MANUAL_ONLY] for Clan War / Games / Donations).
     */
    fun classifyQuestAction(
        title: String,
        description: String,
        source: GemQuestSource,
    ): GemQuestActionType {
        val norm = ResourceParser.normalizeForMatch("$title $description")

        // 1. Strict MANUAL_ONLY checks first so Clan War / Clan Games / Donations / Defenses
        //    never trigger futile farming loops!
        val isManualOnly = norm.contains("hoi chien") ||
            norm.contains("giai dau chien tranh") ||
            norm.contains("chien tranh hoi") ||
            norm.contains("clan war") ||
            norm.contains("war league") ||
            norm.contains("tro choi hoi") ||
            norm.contains("clan games") ||
            norm.contains("kinh do hoi") ||
            norm.contains("clan capital") ||
            norm.contains("vien tro") ||
            norm.contains("donate") ||
            norm.contains("friend in need") ||
            norm.contains("phong thu thanh cong") ||
            norm.contains("bat kha xam pham") ||
            norm.contains("unbreakable") ||
            norm.contains("defend against") ||
            norm.contains("choi don") ||
            norm.contains("single player") ||
            norm.contains("goblin") ||
            norm.contains("yeu tinh") ||
            norm.contains("sieu quan") ||
            norm.contains("super troop") ||
            norm.contains("nguoi theo doi giai dau") ||
            norm.contains("dat giai dau") ||
            norm.contains("ban be") ||
            norm.contains("ket noi supercell")
        if (isManualOnly) return GemQuestActionType.MANUAL_ONLY

        // 2. Obstacle clearing ("Người dọn vườn" / "Nice and Tidy" / "Loại bỏ chướng ngại vật")
        val isObstacles = norm.contains("chuong ngai vat") ||
            norm.contains("obstacle") ||
            norm.contains("nguoi don vuon") ||
            norm.contains("nice and tidy") ||
            norm.contains("cay coi") ||
            norm.contains("bui ram") ||
            norm.contains("don cay") ||
            norm.contains("loai bo") ||
            norm.contains("hop ngoc") ||
            norm.contains("gem box")
        if (isObstacles) return GemQuestActionType.CLEAR_OBSTACLES

        // 3. Resource collection challenges ("Thu thập 200.000 Vàng từ Mỏ Vàng")
        val isCollect = (norm.contains("thu thap") || norm.contains("collect")) &&
            (norm.contains("mo vang") || norm.contains("may hut dau") || norm.contains("gold mine") ||
                norm.contains("elixir collector") || norm.contains("dau den") || norm.contains("dark elixir drill"))
        if (isCollect) return GemQuestActionType.COLLECT_RESOURCES

        // 4. Builder Base battles & achievements
        val mentionsBuilderBase = source == GemQuestSource.BUILDER_ACHIEVEMENT ||
            norm.contains("can cu tho xay") ||
            norm.contains("nha tho xay") ||
            norm.contains("builder base") ||
            norm.contains("sanh tho xay") ||
            norm.contains("builder hall") ||
            norm.contains("thap dong ho") ||
            norm.contains("clock tower") ||
            norm.contains("may chien dau") ||
            norm.contains("battle machine")
        if (mentionsBuilderBase) {
            val isBuilderUpgrade = (norm.contains("nang cap") || norm.contains("upgrade") || norm.contains("xay dung") || norm.contains("tai thiet")) &&
                !norm.contains("pha huy") && !norm.contains("destroy") && !norm.contains("thang") && !norm.contains("win")
            return if (isBuilderUpgrade) GemQuestActionType.UPGRADE_BUILDING else GemQuestActionType.BUILDER_BATTLE
        }

        // 5. Building / Storage / Wall upgrades ("Nâng cấp Kho Vàng lên cấp...", "Bắt đầu 1 lượt nâng cấp")
        val isUpgrade = (norm.contains("nang cap") || norm.contains("upgrade") || norm.contains("xay dung") || norm.contains("bigger coffers") || norm.contains("kho chua")) &&
            !norm.contains("pha huy") && !norm.contains("destroy") && !norm.contains("tran chien")
        if (isUpgrade) return GemQuestActionType.UPGRADE_BUILDING

        // 6. Home Village Multiplayer battles (wins, stars, loot stolen, destroying buildings/walls)
        val isHomeBattle = norm.contains("nhieu nguoi choi") ||
            norm.contains("multiplayer") ||
            norm.contains("chien tich") ||
            norm.contains("chien thang") ||
            norm.contains("chinh phuc") ||
            norm.contains("conqueror") ||
            norm.contains("sweet victory") ||
            norm.contains("cuop") ||
            norm.contains("steal") ||
            norm.contains("gold grab") ||
            norm.contains("elixir escapade") ||
            norm.contains("heroic heist") ||
            norm.contains("pha huy") ||
            norm.contains("destroy") ||
            norm.contains("sao") ||
            norm.contains("star") ||
            norm.contains("wall buster") ||
            norm.contains("pha tuong") ||
            norm.contains("humiliator") ||
            norm.contains("tran chien lang chinh") ||
            norm.contains("home village battle") ||
            norm.contains("cup") ||
            norm.contains("troph")
        if (isHomeBattle) return GemQuestActionType.HOME_BATTLE

        return GemQuestActionType.MANUAL_ONLY
    }

    /**
     * Merges freshly scanned quests into the previously saved list, updating progress & rewards
     * in place while keeping quests from other tabs that weren't visited in this pass.
     */
    fun mergeDetectedQuests(
        existing: List<GemQuestItem>,
        fresh: List<GemQuestItem>,
        scannedSources: Set<GemQuestSource>,
    ): List<GemQuestItem> {
        val freshById = fresh.associateBy { it.id }
        val keptOld = existing.filter { item ->
            item.source !in scannedSources && item.id !in freshById
        }
        val combined = mutableMapOf<String, GemQuestItem>()
        for (item in keptOld) combined[item.id] = item
        for (item in fresh) {
            val prev = combined[item.id]
            combined[item.id] = if (prev == null || item.progressPercent >= prev.progressPercent || item.lastSeenAtMs >= prev.lastSeenAtMs) {
                item
            } else {
                prev
            }
        }
        return combined.values.toList()
    }

    fun buildStableQuestId(source: GemQuestSource, title: String): String {
        val slug = ResourceParser.normalizeForMatch(title)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(36)
        return "${source.name}:$slug"
    }

    private fun isNoiseQuestText(raw: String): Boolean {
        val norm = ResourceParser.normalizeForMatch(raw)
        if (norm.isBlank()) return true
        if (norm.contains("phan thuong") || norm == "reward" || norm == "rewards") return true
        if (norm == "lang chinh" || norm == "can cu tho xay" || norm == "kinh do hoi") return true
        if (norm == "ho so cua toi" || norm == "hoi cua toi" || norm == "thanh tich" || norm == "achievements") return true
        // Skip pure numeric strings (XP / Gem / Trophy numbers)
        val letters = raw.count { it.isLetter() }
        if (letters < 3) return true
        return false
    }

    private fun cleanQuestText(raw: String): String {
        return raw.replace(Regex("\\s+"), " ").trim()
    }

    private fun parseDigitsStrict(raw: String): Long? {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                in '0'..'9' -> sb.append(ch)
                'O', 'o' -> sb.append('0')
                'I', 'l', '|' -> sb.append('1')
                ' ', '.', ',' -> Unit
                else -> return null
            }
        }
        if (sb.isEmpty()) return null
        return sb.toString().toLongOrNull()
    }
}
