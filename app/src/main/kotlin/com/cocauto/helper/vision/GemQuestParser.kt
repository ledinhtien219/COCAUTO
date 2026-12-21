package com.cocauto.helper.vision

import com.cocauto.helper.model.GemQuestActionType
import com.cocauto.helper.model.GemQuestItem
import com.cocauto.helper.model.GemQuestSource
import kotlin.math.abs

/**
 * Pure-Kotlin OCR parser that extracts structured Clash of Clans Achievements & Season Challenges
 * (title, description, progress current/target, Gem reward, and tailored automation strategy) from
 * on-screen ML Kit OCR text lines across both Vietnamese and English game UIs.
 */
object GemQuestParser {

    private val progressRegex = Regex("""^([0-9OoIl|][0-9OoIl|\s.,]{0,14})\s*/\s*([0-9OoIl|][0-9OoIl|\s.,]{0,14})$""")
    private val inlineProgressRegex = Regex("""([0-9][0-9\s.,]{0,14})\s*/\s*([0-9][0-9\s.,]{0,14})""")
    private val numericTokenRegex = Regex("""[0-9OoIl|]+""")

    /**
     * Parses a fraction like "73/75", "249/500", "723650/1000000", "5547008/15000000",
     * "1 250/2 500", "15.000/100.000" into (current, target).
     * Rejects non-quest fractions (e.g., 0 target, clock times, absurd ratios).
     */
    fun parseProgressFraction(raw: String): Pair<Long, Long>? {
        val trimmed = raw.trim()
        if (trimmed.isBlank() || trimmed.contains(":") || trimmed.contains("%")) return null
        val match = progressRegex.matchEntire(trimmed)
            ?: (if (trimmed.length <= 30) inlineProgressRegex.find(trimmed) else null)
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
            // Cover the full scrollable list viewport including the bottom visible card (up to 0.985f)
            if (line.bounds.centerY !in 0.18f..0.985f) continue
            // On Achievements, progress bars & Claim buttons sit on the right half (x >= 0.56).
            // On Season Challenges, progress fractions can sit slightly further left (x >= 0.42).
            val minAnchorX = if (source == GemQuestSource.SEASON_CHALLENGE) 0.42f else 0.56f
            if (line.bounds.centerX < minAnchorX) continue

            val frac = parseProgressFraction(line.text)
            if (frac != null) {
                val dup = anchors.any { abs(it.line.bounds.centerY - line.bounds.centerY) < 0.055f }
                if (!dup) {
                    anchors.add(RowAnchor(line, frac.first, frac.second, claimableNow = frac.first >= frac.second))
                }
                continue
            }

            if (ResourceParser.isClaimRewardButtonText(line.text)) {
                val dup = anchors.any { abs(it.line.bounds.centerY - line.bounds.centerY) < 0.055f }
                if (!dup) {
                    anchors.add(RowAnchor(line, current = 1L, target = 1L, claimableNow = true))
                }
            }
        }

        if (anchors.isEmpty()) return emptyList()

        // Assign each non-anchor OCR line strictly to its NEAREST vertical row anchor so adjacent
        // achievement cards never bleed titles, descriptions, or Gem numbers into each other!
        val anchorBuckets = Array(anchors.size) { mutableListOf<OcrTextLine>() }
        for (other in lines) {
            if (anchors.any { it.line === other }) continue
            if (other.bounds.left < 0.08f || other.bounds.centerX > 0.96f) continue

            var bestIdx = -1
            var bestDist = Float.MAX_VALUE
            for (i in anchors.indices) {
                val dy = other.bounds.centerY - anchors[i].line.bounds.centerY
                if (dy in -0.078f..0.068f) {
                    val dist = abs(dy)
                    if (dist < bestDist) {
                        bestDist = dist
                        bestIdx = i
                    }
                }
            }
            if (bestIdx >= 0) {
                anchorBuckets[bestIdx].add(other)
            }
        }

        val parsed = mutableListOf<GemQuestItem>()
        for (i in anchors.indices) {
            val anchor = anchors[i]
            val rowLines = anchorBuckets[i]

            // Skip already-fully-completed rows ("Đã hoàn thành!" / "Completed!" / "Tổng số ... đã ...")
            val rowCombinedNorm = ResourceParser.normalizeForMatch(rowLines.joinToString(" ") { it.text })
            if (!anchor.claimableNow &&
                (rowCombinedNorm.contains("da hoan thanh") || rowCombinedNorm.contains("completed"))
            ) {
                continue
            }

            // 1. Extract Title & Description from the left-middle text column (x < 0.59, left >= 0.08)
            val textLines = rowLines
                .filter { line ->
                    line.bounds.centerX < 0.59f &&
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

            // 2. Extract Gem reward: handles both separate columns ("1000", "20") AND merged ML Kit
            //    lines ("1000 20", "2000 250", "500 100") to the left of the progress bar / Claim button!
            val gemReward = if (source == GemQuestSource.SEASON_CHALLENGE) {
                0
            } else {
                extractRightmostGemReward(rowLines, anchorLeftX = anchor.line.bounds.left)
            }

            // 3. Classify exact actionable strategy from Title + Description + Source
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
     * Extracts the Gem reward (5..2000) situated to the left of the progress bar / Claim button,
     * robustly distinguishing XP (left column) from Gems (right column) even when ML Kit merges
     * both numbers into one line such as "1000 20", "2000 250", or "500 100".
     */
    fun extractRightmostGemReward(rowLines: List<OcrTextLine>, anchorLeftX: Float): Int {
        val rewardLines = rowLines
            .filter { other ->
                other.bounds.centerX in 0.48f..(anchorLeftX + 0.025f) &&
                    !other.text.contains("/") &&
                    !other.text.contains("%") &&
                    other.text.count { it.isLetter() } <= 2
            }
            .sortedByDescending { it.bounds.centerX }

        for (line in rewardLines) {
            val gem = parseGemNumberFromRewardLine(line.text)
            if (gem != null) return gem
        }
        return 0
    }

    internal fun parseGemNumberFromRewardLine(raw: String): Int? {
        val tokens = numericTokenRegex.findAll(raw)
            .mapNotNull { m -> parseDigitsStrict(m.value)?.let { m.value to it } }
            .toList()
        if (tokens.isEmpty()) return null

        // Single clean number (e.g. "20", "250", "100")
        if (tokens.size == 1) {
            val v = tokens[0].second
            return v.takeIf { it in 5L..2_000L }?.toInt()
        }

        // Multiple whitespace-separated numeric tokens on one horizontal row:
        // Distinguish thousands-formatted single value ("1 000" -> 1000) from merged XP + Gem
        // ("1000 20" -> 20, "2000 250" -> 250, "500 100" -> 100, "1 000 20" -> 20, "2 000 250" -> 250)
        val firstRaw = tokens.first().first
        val lastRaw = tokens.last().first
        val lastVal = tokens.last().second

        if (tokens.size == 2 &&
            firstRaw.length in 1..2 &&
            lastRaw.length == 3 &&
            lastRaw == "000"
        ) {
            // Genuine single thousands number like "1 000" or "2 000"
            val combined = (tokens[0].second * 1_000L) + lastVal
            return combined.takeIf { it in 5L..2_000L }?.toInt()
        }

        // Otherwise rightmost token is the Gem column!
        return lastVal.takeIf { it in 5L..2_000L }?.toInt()
    }

    /**
     * Classifies a Clash of Clans Achievement or Season Challenge into the exact tailored bot
     * strategy that can progress it automatically (or [GemQuestActionType.MANUAL_ONLY] for
     * Clan War / Clan Games / Donations / Defenses / Social).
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
            norm.contains("ban trong hoan nan") ||
            norm.contains("donate") ||
            norm.contains("friend in need") ||
            norm.contains("chia se la quan tam") ||
            norm.contains("sharing is caring") ||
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
            norm.contains("ket noi supercell") ||
            norm.contains("supercell id") ||
            norm.contains("bao ve lang") ||
            norm.contains("keep your village safe")
        if (isManualOnly) return GemQuestActionType.MANUAL_ONLY

        // 2. Obstacle clearing ("Gọn gàng và Sạch sẽ" / "Người dọn vườn" / "Nice and Tidy")
        val isObstacles = norm.contains("chuong ngai vat") ||
            norm.contains("obstacle") ||
            norm.contains("gon gang va sach se") ||
            norm.contains("nguoi don vuon") ||
            norm.contains("nice and tidy") ||
            norm.contains("cay coi") ||
            norm.contains("bui cay") ||
            norm.contains("bui ram") ||
            norm.contains("don cay") ||
            norm.contains("loai bo") ||
            norm.contains("hop ngoc") ||
            norm.contains("gem box")
        if (isObstacles) return GemQuestActionType.CLEAR_OBSTACLES

        // 3. Clan Castle Treasury collection ("Thủ quỹ" / "Treasurer" / "Ngân khố")
        val isTreasury = norm.contains("ngan kho") ||
            norm.contains("treasury") ||
            norm.contains("thu quy") ||
            norm.contains("treasurer")
        if (isTreasury) return GemQuestActionType.COLLECT_TREASURY

        // 4. Season Challenge Points meta-achievement ("Mùa giải Thành công" / "Well Seasoned")
        val isSeasonMeta = source != GemQuestSource.SEASON_CHALLENGE &&
            (norm.contains("mua giai thanh cong") ||
                norm.contains("well seasoned") ||
                norm.contains("thu thach mua") ||
                norm.contains("season challenge"))
        if (isSeasonMeta) return GemQuestActionType.SEASON_POINTS

        // 5. Resource collection challenges ("Thu thập 200.000 Vàng từ Mỏ Vàng")
        val isCollect = (norm.contains("thu thap") || norm.contains("collect")) &&
            (norm.contains("mo vang") || norm.contains("may hut dau") || norm.contains("may thu tien duoc") ||
                norm.contains("gian khoan") || norm.contains("gold mine") ||
                norm.contains("elixir collector") || norm.contains("dark elixir drill"))
        if (isCollect) return GemQuestActionType.COLLECT_RESOURCES

        // 6. Builder Base battles & upgrades
        val mentionsBuilderBase = source == GemQuestSource.BUILDER_ACHIEVEMENT ||
            norm.contains("can cu tho xay") ||
            norm.contains("nha tho xay") ||
            norm.contains("builder base") ||
            norm.contains("sanh tho xay") ||
            norm.contains("hoi truong tho xay") ||
            norm.contains("builder hall") ||
            norm.contains("thap dong ho") ||
            norm.contains("clock tower") ||
            norm.contains("may chien dau") ||
            norm.contains("battle machine")
        if (mentionsBuilderBase) {
            val isBuilderUpgrade = (norm.contains("nang cap") || norm.contains("upgrade") ||
                norm.contains("xay dung") || norm.contains("tai thiet") || norm.contains("trang bi")) &&
                !norm.contains("pha huy") && !norm.contains("destroy") && !norm.contains("thang") && !norm.contains("win")
            return if (isBuilderUpgrade) GemQuestActionType.UPGRADE_BUILDING else GemQuestActionType.BUILDER_BATTLE
        }

        // 7. Resource-specific Home Village Loot Stealing Achievements
        val isStealAction = norm.contains("danh cap") || norm.contains("cuop") || norm.contains("steal") ||
            norm.contains("heist") || norm.contains("grab") || norm.contains("escapade")
        if (isStealAction) {
            if (norm.contains("hac tien duoc") || norm.contains("dau den") ||
                norm.contains("dark elixir") || norm.contains("anh hung trom cuop") ||
                norm.contains("heroic heist")
            ) {
                return GemQuestActionType.HOME_LOOT_DARK_ELIXIR
            }
            if (norm.contains("tien duoc") || norm.contains("elixir")) {
                return GemQuestActionType.HOME_LOOT_ELIXIR
            }
            if (norm.contains("vang") || norm.contains("gold")) {
                return GemQuestActionType.HOME_LOOT_GOLD
            }
        }

        // 8. Building / Storage / Clan Castle upgrades ("Kho chứa lớn hơn", "Xây dựng Đế chế", "Nâng cấp...")
        val isUpgrade = (norm.contains("nang cap") || norm.contains("upgrade") || norm.contains("xay dung") ||
            norm.contains("bigger coffers") || norm.contains("kho chua lon hon") ||
            norm.contains("xay dung de che") || norm.contains("empire builder") ||
            norm.contains("mo khoa rong") || norm.contains("release the beasts")) &&
            !norm.contains("pha huy") && !norm.contains("destroy") && !norm.contains("tran chien")
        if (isUpgrade) return GemQuestActionType.UPGRADE_BUILDING

        // 9. Home Village Multiplayer battles (wins, stars, trophies, destroying TH/Walls/Defenses)
        val isHomeBattle = norm.contains("nhieu nguoi choi") ||
            norm.contains("multiplayer") ||
            norm.contains("chien tich") ||
            norm.contains("chien thang") ||
            norm.contains("chinh phuc") ||
            norm.contains("conqueror") ||
            norm.contains("sweet victory") ||
            norm.contains("lien minh") ||
            norm.contains("league all-star") ||
            norm.contains("pha huy") ||
            norm.contains("destroy") ||
            norm.contains("sao") ||
            norm.contains("star") ||
            norm.contains("wall buster") ||
            norm.contains("pha tuong") ||
            norm.contains("humiliator") ||
            norm.contains("si nhuc") ||
            norm.contains("tran chien lang chinh") ||
            norm.contains("home village battle") ||
            norm.contains("cup") ||
            norm.contains("troph") ||
            norm.contains("x-bow") ||
            norm.contains("thap dia nguc") ||
            norm.contains("inferno") ||
            norm.contains("dai bang") ||
            norm.contains("eagle") ||
            norm.contains("phao tan xa") ||
            norm.contains("scattershot") ||
            norm.contains("sung coi") ||
            norm.contains("mortar") ||
            norm.contains("nha chinh") ||
            norm.contains("town hall") ||
            norm.contains("khong the ngan can")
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
            combined[item.id] = if (prev == null || item.lastSeenAtMs >= prev.lastSeenAtMs) {
                if (item.gemReward == 0 && prev != null && prev.gemReward > 0) {
                    item.copy(gemReward = prev.gemReward)
                } else {
                    item
                }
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
