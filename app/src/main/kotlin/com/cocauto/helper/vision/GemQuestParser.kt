package com.cocauto.helper.vision

import com.cocauto.helper.model.GemQuestActionType
import com.cocauto.helper.model.GemQuestItem
import com.cocauto.helper.model.GemQuestSource
import kotlin.math.abs

/**
 * Pure-Kotlin OCR parser that extracts structured Clash of Clans Achievements & Season Challenges
 * from on-screen ML Kit OCR text lines across both Vietnamese and English game UIs.
 *
 * Uses Clash of Clans's crisp sans-serif description lines + a canonical Achievement catalog so
 * stylized all-caps outlined title fonts NEVER cause garbled labels, duplicate entries across
 * scroll frames, or wrong quest categories!
 */
object GemQuestParser {

    private val progressRegex = Regex("""^([0-9OoIl|][0-9OoIl|\s.,]{0,14})\s*/\s*([0-9OoIl|][0-9OoIl|\s.,]{0,14})$""")
    private val inlineProgressRegex = Regex("""([0-9][0-9\s.,]{0,14})\s*/\s*([0-9][0-9\s.,]{0,14})""")
    private val numericTokenRegex = Regex("""[0-9OoIl|]+""")
    private val descriptionTargetRegex = Regex("""\b(\d{1,3}(?:[\s.,]\d{3})+|\d{1,9})\b""")

    private data class CanonicalAchievement(
        val key: String,
        val displayTitle: String,
        val source: GemQuestSource,
        val actionType: GemQuestActionType,
        val matcher: (String) -> Boolean,
    )

    /**
     * Canonical Clash of Clans Achievement definitions (Vietnamese + English) matched primarily
     * against the clean sans-serif description text so ML Kit font distortion on stylized titles
     * NEVER creates duplicate or unreadable quest entries!
     */
    private val canonicalCatalog: List<CanonicalAchievement> = listOf(
        // --- 1. Strictly MANUAL / Non-Auto Achievements (checked first so they NEVER trigger futile loops!) ---
        CanonicalAchievement(
            key = "campaign_goblin_stars",
            displayTitle = "Bản đồ Chiến dịch (Chơi đơn)",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            matcher = { n ->
                n.contains("ban do chien") || n.contains("campaign map") ||
                    n.contains("yeu tinh") || n.contains("yeu tin") || n.contains("yeu fin") ||
                    n.contains("bon yeu") || n.contains("goblin") ||
                    n.contains("rong khong lo") || n.contains("m.o.m.m.a") || n.contains("m.0.m.m.a")
            },
        ),
        CanonicalAchievement(
            key = "clan_capital_raid_gold",
            displayTitle = "Cướp Vàng Kinh đô Hội",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            matcher = { n ->
                (n.contains("vang kinh do") || n.contains("capital gold")) &&
                    (n.contains("cuop") || n.contains("dot kich") || n.contains("raid") || n.contains("loot"))
            },
        ),
        CanonicalAchievement(
            key = "clan_capital_contribute",
            displayTitle = "Đóng góp Kinh đô Hội",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            matcher = { n ->
                n.contains("kinh do hoi") || n.contains("clan capital") || n.contains("vang kinh do") || n.contains("capital gold")
            },
        ),
        CanonicalAchievement(
            key = "clan_war_league_stars",
            displayTitle = "Huyền thoại Giải đấu Chiến tranh",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            matcher = { n -> n.contains("giai dau chien tranh") || n.contains("war league") },
        ),
        CanonicalAchievement(
            key = "clan_war_stars",
            displayTitle = "Chiến tướng Hội chiến",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            matcher = { n -> n.contains("hoi chien") || n.contains("clan war") },
        ),
        CanonicalAchievement(
            key = "clan_games",
            displayTitle = "Quán quân Trò chơi Hội",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            matcher = { n -> n.contains("tro choi hoi") || n.contains("clan games") },
        ),
        CanonicalAchievement(
            key = "donate_siege",
            displayTitle = "Chia sẻ Cỗ máy Công thành",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            matcher = { n -> (n.contains("dong gop") || n.contains("donate") || n.contains("vien tro")) && (n.contains("cong thanh") || n.contains("siege")) },
        ),
        CanonicalAchievement(
            key = "donate_spells",
            displayTitle = "Chia sẻ Thần chú",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            matcher = { n -> (n.contains("dong gop") || n.contains("donate") || n.contains("vien tro")) && (n.contains("than chu") || n.contains("spell")) },
        ),
        CanonicalAchievement(
            key = "donate_troops",
            displayTitle = "Bạn trong hoạn nạn (Viện trợ)",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            matcher = { n ->
                n.contains("luc luong tiep vien") || n.contains("vien tro") ||
                    n.contains("friend in need") || n.contains("ban trong hoan nan") ||
                    n.contains("donate")
            },
        ),
        CanonicalAchievement(
            key = "super_troops",
            displayTitle = "Cường hóa Siêu Binh lính",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            matcher = { n -> n.contains("sieu binh linh") || n.contains("sieu quan") || n.contains("super troop") || n.contains("cuong hoa") },
        ),
        CanonicalAchievement(
            key = "unbreakable_defense",
            displayTitle = "Bất khả xâm phạm (Phòng thủ)",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            matcher = { n -> n.contains("phong thu thanh cong") || n.contains("bat kha xam pham") || n.contains("unbreakable") || n.contains("defend against") },
        ),
        CanonicalAchievement(
            key = "gear_up_buildings",
            displayTitle = "Củng cố công trình (Gear Up)",
            source = GemQuestSource.BUILDER_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            matcher = { n -> n.contains("cung co") || n.contains("gear up") },
        ),
        CanonicalAchievement(
            key = "ranked_league_milestone",
            displayTitle = "Đạt Giải đấu Xếp hạng",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            matcher = { n ->
                n.contains("dat giai dau") || n.contains("giai dau man di") ||
                    n.contains("giai dau valkyrie") || n.contains("giai dau p.e.k.k.a") ||
                    n.contains("giai dau rong") || n.contains("giai dau chien binh") ||
                    n.contains("league all-star")
            },
        ),

        // --- 2. Auto-Actionable Special Achievements ---
        CanonicalAchievement(
            key = "nice_and_tidy",
            displayTitle = "Gọn gàng và Sạch sẽ",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.CLEAR_OBSTACLES,
            matcher = { n ->
                n.contains("chuong ngai vat") || n.contains("obstacle") ||
                    n.contains("gon gang va sach se") || n.contains("nice and tidy") ||
                    n.contains("nguoi don vuon") || (n.contains("loai bo") && n.contains("cay"))
            },
        ),
        CanonicalAchievement(
            key = "treasurer",
            displayTitle = "Thủ quỹ (Ngân khố Hội Thành)",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.COLLECT_TREASURY,
            matcher = { n -> n.contains("ngan kho") || n.contains("treasury") || n.contains("thu quy") || n.contains("treasurer") },
        ),
        CanonicalAchievement(
            key = "well_seasoned",
            displayTitle = "Mùa giải Thành công",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.SEASON_POINTS,
            matcher = { n -> n.contains("mua giai thanh cong") || n.contains("well seasoned") || n.contains("thu thach mua") || n.contains("season challenge") },
        ),

        // --- 3. Builder Base Achievements (live inside the unified Profile list!) ---
        CanonicalAchievement(
            key = "bb_upgrade_hall",
            displayTitle = "Nâng cấp Hội trường Thợ xây",
            source = GemQuestSource.BUILDER_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            matcher = { n -> (n.contains("nang cap") || n.contains("upgrade")) && (n.contains("hoi truong tho xay") || n.contains("builder hall") || n.contains("sanh tho xay")) },
        ),
        CanonicalAchievement(
            key = "bb_destroy_halls",
            displayTitle = "Phá hủy Hội trường Thợ xây",
            source = GemQuestSource.BUILDER_ACHIEVEMENT,
            actionType = GemQuestActionType.BUILDER_BATTLE,
            matcher = { n -> (n.contains("pha huy") || n.contains("pha hu") || n.contains("destroy")) && (n.contains("hoi truong tho xay") || n.contains("builder hall") || n.contains("nha tho xay")) },
        ),
        CanonicalAchievement(
            key = "bb_trophies_stars",
            displayTitle = "Chiến tích Trận chiến Thợ xây",
            source = GemQuestSource.BUILDER_ACHIEVEMENT,
            actionType = GemQuestActionType.BUILDER_BATTLE,
            matcher = { n ->
                n.contains("tran chien tho xay") || n.contains("builder battle") ||
                    n.contains("can cu tho xay") || n.contains("builder base")
            },
        ),

        // --- 4. Home Village Resource Loot Achievements ---
        CanonicalAchievement(
            key = "heroic_heist",
            displayTitle = "Anh hùng Trộm cướp (Hắc Tiên dược)",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_LOOT_DARK_ELIXIR,
            matcher = { n ->
                n.contains("hac tien duoc") || n.contains("dau den") ||
                    n.contains("dark elixir") || n.contains("heroic heist") || n.contains("anh hung trom cuop")
            },
        ),
        CanonicalAchievement(
            key = "elixir_escapade",
            displayTitle = "Hành trình kiếm Tiên dược",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_LOOT_ELIXIR,
            matcher = { n -> (n.contains("danh cap") || n.contains("cuop") || n.contains("steal")) && (n.contains("tien duoc") || n.contains("elixir")) },
        ),
        CanonicalAchievement(
            key = "gold_grab",
            displayTitle = "Cướp vàng",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_LOOT_GOLD,
            matcher = { n -> (n.contains("danh cap") || n.contains("cuop") || n.contains("steal")) && (n.contains("vang") || n.contains("gold")) && !n.contains("kinh do") && !n.contains("ngan kho") },
        ),

        // --- 5. Home Village Multiplayer Battle Achievements ---
        CanonicalAchievement(
            key = "sweet_victory",
            displayTitle = "Chiến thắng ngọt ngào!",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n ->
                n.contains("ngot ngao") || n.contains("n9ot") || n.contains("sweet victory") ||
                    ((n.contains("chien tich") || n.contains("chen tich")) && (n.contains("nhieu nguoi choi") || n.contains("nhieu ng")))
            },
        ),
        CanonicalAchievement(
            key = "conqueror",
            displayTitle = "Kẻ chinh phục",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> (n.contains("thang") || n.contains("win")) && (n.contains("nhieu nguoi choi") || n.contains("multiplayer")) },
        ),
        CanonicalAchievement(
            key = "humiliator",
            displayTitle = "Kẻ hạ nhục (Phá Nhà Chính)",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n ->
                (n.contains("pha huy") || n.contains("destroy")) &&
                    (n.contains("nha chinh") || n.contains("town hall")) &&
                    !n.contains("vu trang") && !n.contains("weapon")
            },
        ),
        CanonicalAchievement(
            key = "weaponized_th",
            displayTitle = "Phá Nhà Chính có vũ trang (TH12+)",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> (n.contains("nha chinh") || n.contains("town hall")) && (n.contains("vu trang") || n.contains("weapon")) },
        ),
        CanonicalAchievement(
            key = "wall_buster",
            displayTitle = "Phá tường",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> (n.contains("pha huy") || n.contains("destroy")) && (n.contains("tuong") || n.contains("wall")) },
        ),
        CanonicalAchievement(
            key = "mortar_mauler",
            displayTitle = "Kẻ diệt Súng cối",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> n.contains("sung coi") || n.contains("mortar") },
        ),
        CanonicalAchievement(
            key = "union_buster",
            displayTitle = "Phá hủy Lều Thợ xây",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> (n.contains("leu tho xay") || n.contains("builder") && n.contains("hut")) && (n.contains("pha huy") || n.contains("destroy") || n.contains("nhieu nguoi choi")) },
        ),
        CanonicalAchievement(
            key = "xbow_exterminator",
            displayTitle = "Kẻ hủy diệt Tháp cung (X-Bow)",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> n.contains("thap cung") || n.contains("x-bow") || n.contains("xbow") },
        ),
        CanonicalAchievement(
            key = "firefighter_inferno",
            displayTitle = "Phá Tháp Địa ngục (Inferno)",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> n.contains("dia nguc") || n.contains("inferno") },
        ),
        CanonicalAchievement(
            key = "anti_artillery",
            displayTitle = "Kháng Pháo (Pháo Đại Bàng)",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> n.contains("dai bang") || n.contains("eagle") || n.contains("khang phao") },
        ),
        CanonicalAchievement(
            key = "shattered_scattered",
            displayTitle = "Phá hủy Máy bắn đá",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> n.contains("may ban da") || n.contains("scattershot") },
        ),
        CanonicalAchievement(
            key = "monolith_masher",
            displayTitle = "Phá hủy Pháo đài đá (Monolith)",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> n.contains("phao dai da") || n.contains("monolith") },
        ),
        CanonicalAchievement(
            key = "ricochet_cannon",
            displayTitle = "Phá hủy Đại bác bật nảy",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> n.contains("dai bac") && (n.contains("bat nay") || n.contains("bai nay") || n.contains("nay")) || n.contains("ricochet") },
        ),
        CanonicalAchievement(
            key = "spell_tower_buster",
            displayTitle = "Phá hủy Tháp Thần chú",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> n.contains("thap phep") || n.contains("thap than chu") || n.contains("spell tower") },
        ),
        CanonicalAchievement(
            key = "crafted_defense_buster",
            displayTitle = "Phá hủy Phòng thủ tự chế",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> n.contains("phong thu tu che") || n.contains("crafted defense") },
        ),
        CanonicalAchievement(
            key = "firespitter_buster",
            displayTitle = "Phá hủy Súng phun lửa",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> n.contains("phun lua") || n.contains("sung phun") || n.contains("firespitter") },
        ),
        CanonicalAchievement(
            key = "multi_gear_tower_buster",
            displayTitle = "Phá hủy Tháp Đa năng",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> n.contains("thap da nang") || n.contains("taap da vang") || n.contains("multi-gear") },
        ),
        CanonicalAchievement(
            key = "multi_archer_buster",
            displayTitle = "Phá hủy Tháp Cung Đa Tiễn",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            matcher = { n -> n.contains("da tien") || n.contains("multi-archer") },
        ),

        // --- 6. Building Upgrades ---
        CanonicalAchievement(
            key = "empire_builder",
            displayTitle = "Xây dựng Đế chế (Nâng Hội Thành)",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.UPGRADE_BUILDING,
            matcher = { n -> (n.contains("nang cap") || n.contains("upgrade") || n.contains("tai thiet")) && (n.contains("hoi thanh") || n.contains("clan castle")) },
        ),
        CanonicalAchievement(
            key = "bigger_coffers",
            displayTitle = "Kho chứa lớn hơn",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.UPGRADE_BUILDING,
            matcher = { n -> n.contains("kho chua lon hon") || n.contains("bigger coffers") || (n.contains("nang cap") && n.contains("kho vang")) },
        ),
    )

    /**
     * Parses a fraction like "73/75", "249/500", "723650/1000000", "5547008/15000000",
     * "1 250/2 500", "15.000/100.000" into (current, target).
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
     * - Player Profile -> Thành tích (unified list containing Home + Builder Base + Clan Capital!)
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
            // Cover the scrollable list viewport (skipping fixed top tabs & clipped extreme edges)
            if (line.bounds.centerY !in 0.20f..0.975f) continue
            // On Achievements, progress bars & Claim buttons sit strictly on the right side (x >= 0.68)!
            // This rejects Hero/Troop level badges like "1/40" in the Profile Header!
            val minAnchorX = if (source == GemQuestSource.SEASON_CHALLENGE) 0.42f else 0.68f
            if (line.bounds.centerX < minAnchorX) continue

            val frac = parseProgressFraction(line.text)
            if (frac != null) {
                val dup = anchors.any { abs(it.line.bounds.centerY - line.bounds.centerY) < 0.058f }
                if (!dup) {
                    anchors.add(RowAnchor(line, frac.first, frac.second, claimableNow = frac.first >= frac.second))
                }
                continue
            }

            if (ResourceParser.isClaimRewardButtonText(line.text)) {
                val dup = anchors.any { abs(it.line.bounds.centerY - line.bounds.centerY) < 0.058f }
                if (!dup) {
                    anchors.add(RowAnchor(line, current = 1L, target = 1L, claimableNow = true))
                }
            }
        }

        if (anchors.isEmpty()) return emptyList()

        // Assign each non-anchor line strictly to its NEAREST vertical row anchor so adjacent cards never mix!
        val anchorBuckets = Array(anchors.size) { mutableListOf<OcrTextLine>() }
        for (other in lines) {
            if (anchors.any { it.line === other }) continue
            if (other.bounds.left < 0.08f || other.bounds.centerX > 0.96f) continue

            var bestIdx = -1
            var bestDist = Float.MAX_VALUE
            for (i in anchors.indices) {
                val dy = other.bounds.centerY - anchors[i].line.bounds.centerY
                if (dy in -0.072f..0.064f) {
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

            val rowCombinedNorm = ResourceParser.normalizeForMatch(rowLines.joinToString(" ") { it.text })
            if (!anchor.claimableNow &&
                (rowCombinedNorm.contains("da hoan thanh") ||
                    rowCombinedNorm.contains("completed") ||
                    rowCombinedNorm.contains("tong so ") ||
                    rowCombinedNorm.contains("hien tai:"))
            ) {
                continue
            }
            // Reject garbled checkmark-as-fraction artifacts (e.g. "1/4071")
            if (!anchor.claimableNow && anchor.current == 1L && anchor.target == 4071L) {
                continue
            }

            // 1. Extract raw Title & Description from the left-middle column (x < 0.59, left >= 0.08)
            val textLines = rowLines
                .filter { line ->
                    line.bounds.centerX < 0.59f &&
                        !isNoiseQuestText(line.text) &&
                        parseProgressFraction(line.text) == null
                }
                .sortedBy { it.bounds.centerY }

            if (textLines.isEmpty()) continue
            val rawFirst = cleanQuestText(textLines.first().text)
            val rawRest = textLines.drop(1)
                .map { cleanQuestText(it.text) }
                .filter { it.isNotBlank() }
                .joinToString(" ")

            // Filter out Player Header Hero/Troop rows (e.g. "Nữ Hoàng Cung thủ 1/40", "Cỗ máy Công thành 1/401")
            // which have no description sentence and no reward column!
            val combinedRaw = "$rawFirst $rawRest".trim()
            val combinedNorm = ResourceParser.normalizeForMatch(combinedRaw)
            if (source != GemQuestSource.SEASON_CHALLENGE &&
                looksLikeHeroOrTroopHeaderRow(combinedNorm, rawRest, anchor.current, anchor.target)
            ) {
                continue
            }

            // 2. Match against Canonical Achievement Catalog so garbled stylized title fonts NEVER leak into UI!
            val canonical = if (source != GemQuestSource.SEASON_CHALLENGE) {
                matchCanonicalAchievement(combinedNorm)
            } else {
                null
            }

            val finalSource = canonical?.source ?: inferSourceFromText(combinedNorm, source)
            val finalActionType = canonical?.actionType ?: classifyQuestAction(rawFirst, rawRest, finalSource)

            val (finalTitle, finalDescription) = when {
                canonical != null -> {
                    // Use crisp canonical Vietnamese title + clean description (preferring the actual description line!)
                    val descLine = if (rawRest.isNotBlank()) rawRest else if (rawFirst.length >= 16) rawFirst else ""
                    canonical.displayTitle to stripTrailingOcrDigits(descLine)
                }

                rawRest.isNotBlank() -> {
                    // If rawFirst looks garbled (short/nonsense like "eee"), promote clean description!
                    if (looksGarbledTitle(rawFirst) && rawRest.length >= 10) {
                        stripTrailingOcrDigits(rawRest) to ""
                    } else {
                        rawFirst to stripTrailingOcrDigits(rawRest)
                    }
                }

                else -> stripTrailingOcrDigits(rawFirst) to ""
            }
            if (finalTitle.length < 3) continue

            // 3. Cross-validate progress target against explicit target number in description (fixes OCR
            //    clipped digits like "8/150" when description says "15 000 000", or "34/2500" for "250"!)
            val expectedDescTarget = extractTargetNumberFromDescription(finalDescription.ifBlank { combinedRaw })
            var curProg = anchor.current
            var tgtProg = anchor.target
            if (!anchor.claimableNow && expectedDescTarget != null && expectedDescTarget >= 10L) {
                if (tgtProg != expectedDescTarget) {
                    // If OCR clipped or inflated target (e.g. 150 vs 15_000_000, or 2500 vs 250), fix target cleanly!
                    val ratio = maxOf(tgtProg.toDouble() / expectedDescTarget, expectedDescTarget.toDouble() / tgtProg)
                    if (ratio >= 5.0 || tgtProg == expectedDescTarget * 10L || expectedDescTarget == tgtProg * 10L) {
                        tgtProg = expectedDescTarget
                        if (curProg > tgtProg) curProg = tgtProg
                    }
                }
            }

            // 4. Extract Gem reward (supports separate columns AND merged "1000 20", "2000 250", "500 100")
            val gemReward = if (source == GemQuestSource.SEASON_CHALLENGE) {
                0
            } else {
                extractRightmostGemReward(rowLines, anchorLeftX = anchor.line.bounds.left)
            }

            val id = if (canonical != null) {
                // Stable canonical key (+ tier bucket when multiple distinct ranked leagues exist!)
                if (canonical.key == "ranked_league_milestone") {
                    buildStableQuestId(finalSource, finalDescription.ifBlank { finalTitle })
                } else {
                    "ACH:${canonical.key}"
                }
            } else {
                buildStableQuestId(finalSource, finalTitle)
            }

            val candidateItem = GemQuestItem(
                id = id,
                title = finalTitle,
                description = finalDescription,
                source = finalSource,
                actionType = finalActionType,
                currentProgress = curProg,
                targetProgress = tgtProg,
                gemReward = gemReward,
                claimableNow = anchor.claimableNow,
                lastSeenAtMs = nowMs,
            )

            val existingIdx = parsed.indexOfFirst { it.id == id }
            if (existingIdx < 0) {
                parsed.add(candidateItem)
            } else {
                parsed[existingIdx] = mergeBestReading(parsed[existingIdx], candidateItem)
            }
        }
        return parsed
    }

    /**
     * Merges two readings of the SAME quest captured across overlapping scroll frames,
     * preserving the cleanest target, highest non-clipped progress, largest Gem reward, and cleanest text!
     */
    fun mergeBestReading(old: GemQuestItem, incoming: GemQuestItem): GemQuestItem {
        val bestTarget = maxOf(old.targetProgress, incoming.targetProgress)
        val bestProgress = when {
            old.targetProgress == incoming.targetProgress -> maxOf(old.currentProgress, incoming.currentProgress)
            incoming.targetProgress > old.targetProgress -> incoming.currentProgress
            else -> old.currentProgress
        }.coerceAtMost(bestTarget * 2L)

        val bestGem = when {
            incoming.gemReward > 0 && old.gemReward == 0 -> incoming.gemReward
            old.gemReward > 0 && incoming.gemReward == 0 -> old.gemReward
            else -> maxOf(old.gemReward, incoming.gemReward)
        }
        val bestDesc = if (incoming.description.length >= old.description.length) incoming.description else old.description
        val bestTitle = if (old.id.startsWith("ACH:")) old.title else if (incoming.title.length >= old.title.length) incoming.title else old.title

        return incoming.copy(
            title = bestTitle,
            description = bestDesc,
            currentProgress = bestProgress,
            targetProgress = bestTarget,
            gemReward = bestGem,
            claimableNow = old.claimableNow || incoming.claimableNow,
            lastSeenAtMs = maxOf(old.lastSeenAtMs, incoming.lastSeenAtMs),
        )
    }

    fun extractRightmostGemReward(rowLines: List<OcrTextLine>, anchorLeftX: Float): Int {
        val rewardLines = rowLines
            .filter { other ->
                other.bounds.centerX in 0.45f..(anchorLeftX + 0.025f) &&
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

        if (tokens.size == 1) {
            val v = tokens[0].second
            return v.takeIf { it in 5L..2_000L }?.toInt()
        }

        // Handle spaced thousands on the rightmost Gem value (e.g. "1 000", "5000 1 000", "5 000 1 000", "10 000 2 000")
        val prevRaw = tokens[tokens.size - 2].first
        val prevVal = tokens[tokens.size - 2].second
        val lastRaw = tokens.last().first
        val lastVal = tokens.last().second

        if (prevRaw.length == 1 &&
            prevVal in 1L..2L &&
            lastRaw.length == 3 &&
            lastRaw == "000"
        ) {
            val combined = (prevVal * 1_000L) + lastVal
            return combined.takeIf { it in 5L..2_000L }?.toInt()
        }

        return lastVal.takeIf { it in 5L..2_000L }?.toInt()
    }

    /**
     * Classifies a Clash of Clans Achievement or Season Challenge into the exact tailored bot
     * strategy that can progress it automatically (or [GemQuestActionType.MANUAL_ONLY]).
     */
    fun classifyQuestAction(
        title: String,
        description: String,
        source: GemQuestSource,
    ): GemQuestActionType {
        val norm = ResourceParser.normalizeForMatch("$title $description")

        // Check canonical catalog first for 100% consistent classification
        if (source != GemQuestSource.SEASON_CHALLENGE) {
            matchCanonicalAchievement(norm)?.let { return it.actionType }
        }

        // Strict MANUAL_ONLY checks
        val isManualOnly = norm.contains("hoi chien") ||
            norm.contains("giai dau chien tranh") ||
            norm.contains("chien tranh hoi") ||
            norm.contains("clan war") ||
            norm.contains("war league") ||
            norm.contains("tro choi hoi") ||
            norm.contains("clan games") ||
            norm.contains("kinh do hoi") ||
            norm.contains("vang kinh do") ||
            norm.contains("dot kich") ||
            norm.contains("clan capital") ||
            norm.contains("vien tro") ||
            norm.contains("luc luong tiep vien") ||
            norm.contains("dong gop") ||
            norm.contains("ban trong hoan nan") ||
            norm.contains("donate") ||
            norm.contains("friend in need") ||
            norm.contains("phong thu thanh cong") ||
            norm.contains("bat kha xam pham") ||
            norm.contains("unbreakable") ||
            norm.contains("defend against") ||
            norm.contains("ban do chien dich") ||
            norm.contains("campaign map") ||
            norm.contains("choi don") ||
            norm.contains("single player") ||
            norm.contains("goblin") ||
            norm.contains("yeu tinh") ||
            norm.contains("sieu quan") ||
            norm.contains("sieu binh linh") ||
            norm.contains("cuong hoa") ||
            norm.contains("super troop") ||
            norm.contains("cung co") ||
            norm.contains("gear up") ||
            norm.contains("dat giai dau") ||
            norm.contains("ban be") ||
            norm.contains("ket noi supercell") ||
            norm.contains("supercell id")
        if (isManualOnly) return GemQuestActionType.MANUAL_ONLY

        // Obstacles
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

        // Treasury
        if (norm.contains("ngan kho") || norm.contains("treasury") || norm.contains("thu quy") || norm.contains("treasurer")) {
            return GemQuestActionType.COLLECT_TREASURY
        }

        // Season Points meta-achievement
        if (source != GemQuestSource.SEASON_CHALLENGE &&
            (norm.contains("mua giai thanh cong") || norm.contains("well seasoned") ||
                norm.contains("thu thach mua") || norm.contains("season challenge"))
        ) {
            return GemQuestActionType.SEASON_POINTS
        }

        // Resource collection
        if ((norm.contains("thu thap") || norm.contains("collect")) &&
            (norm.contains("mo vang") || norm.contains("may hut dau") || norm.contains("may thu tien duoc") ||
                norm.contains("gian khoan") || norm.contains("gold mine") ||
                norm.contains("elixir collector") || norm.contains("dark elixir drill"))
        ) {
            return GemQuestActionType.COLLECT_RESOURCES
        }

        // Builder Base
        val mentionsBuilderBase = source == GemQuestSource.BUILDER_ACHIEVEMENT ||
            norm.contains("can cu tho xay") ||
            norm.contains("nha tho xay") ||
            norm.contains("tran chien tho xay") ||
            norm.contains("builder base") ||
            norm.contains("sanh tho xay") ||
            norm.contains("hoi truong tho xay") ||
            norm.contains("builder hall") ||
            norm.contains("thap dong ho") ||
            norm.contains("clock tower")
        if (mentionsBuilderBase) {
            val isBuilderUpgrade = (norm.contains("nang cap") || norm.contains("upgrade") ||
                norm.contains("xay dung") || norm.contains("tai thiet")) &&
                !norm.contains("pha huy") && !norm.contains("pha hu") && !norm.contains("destroy") &&
                !norm.contains("thang") && !norm.contains("win")
            return if (isBuilderUpgrade) GemQuestActionType.UPGRADE_BUILDING else GemQuestActionType.BUILDER_BATTLE
        }

        // Resource-specific Home Village loot stealing
        val isStealAction = norm.contains("danh cap") || norm.contains("cuop") || norm.contains("steal") ||
            norm.contains("heist") || norm.contains("grab") || norm.contains("escapade")
        if (isStealAction) {
            if (norm.contains("hac tien duoc") || norm.contains("dau den") || norm.contains("dark elixir") || norm.contains("heroic heist")) {
                return GemQuestActionType.HOME_LOOT_DARK_ELIXIR
            }
            if (norm.contains("tien duoc") || norm.contains("elixir")) {
                return GemQuestActionType.HOME_LOOT_ELIXIR
            }
            if (norm.contains("vang") || norm.contains("gold")) {
                return GemQuestActionType.HOME_LOOT_GOLD
            }
        }

        // Upgrades
        if ((norm.contains("nang cap") || norm.contains("upgrade") || norm.contains("xay dung") || norm.contains("bigger coffers")) &&
            !norm.contains("pha huy") && !norm.contains("destroy") && !norm.contains("tran chien")
        ) {
            return GemQuestActionType.UPGRADE_BUILDING
        }

        // Home Village Multiplayer battles
        val isHomeBattle = norm.contains("nhieu nguoi choi") ||
            norm.contains("multiplayer") ||
            norm.contains("chien tich") ||
            norm.contains("chien thang") ||
            norm.contains("chinh phuc") ||
            norm.contains("conqueror") ||
            norm.contains("sweet victory") ||
            norm.contains("pha huy") ||
            norm.contains("pha hu") ||
            norm.contains("destroy") ||
            norm.contains("tieu diet") ||
            norm.contains("sao") ||
            norm.contains("star") ||
            norm.contains("wall buster") ||
            norm.contains("pha tuong") ||
            norm.contains("humiliator") ||
            norm.contains("tran chien lang chinh") ||
            norm.contains("home village battle")
        if (isHomeBattle) return GemQuestActionType.HOME_BATTLE

        return GemQuestActionType.MANUAL_ONLY
    }

    /**
     * Merges freshly scanned quests into the previously saved list, updating progress & rewards
     * cleanly while keeping quests from sources that weren't scanned in this pass.
     */
    fun mergeDetectedQuests(
        existing: List<GemQuestItem>,
        fresh: List<GemQuestItem>,
        scannedSources: Set<GemQuestSource>,
    ): List<GemQuestItem> {
        // Safety guard: NEVER wipe saved quests when a transient scan fails and returns 0 items!
        if (fresh.isEmpty() && existing.isNotEmpty()) return existing

        val freshById = fresh.associateBy { it.id }
        val keptOld = existing.filter { item ->
            item.source !in scannedSources && item.id !in freshById
        }
        val combined = mutableMapOf<String, GemQuestItem>()
        for (item in keptOld) combined[item.id] = item
        for (item in fresh) {
            val prev = combined[item.id]
            combined[item.id] = if (prev == null) {
                item
            } else {
                // Keep fresh progress (it may have advanced to next star tier!), preserve non-zero gem reward
                if (item.gemReward == 0 && prev.gemReward > 0) item.copy(gemReward = prev.gemReward) else item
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

    private fun matchCanonicalAchievement(normCombined: String): CanonicalAchievement? {
        return canonicalCatalog.firstOrNull { it.matcher(normCombined) }
    }

    private fun inferSourceFromText(normCombined: String, fallback: GemQuestSource): GemQuestSource {
        if (fallback == GemQuestSource.SEASON_CHALLENGE) return GemQuestSource.SEASON_CHALLENGE
        return if (normCombined.contains("tho xay") &&
            (normCombined.contains("hoi truong") || normCombined.contains("tran chien tho xay") || normCombined.contains("can cu"))
        ) {
            GemQuestSource.BUILDER_ACHIEVEMENT
        } else {
            GemQuestSource.HOME_ACHIEVEMENT
        }
    }

    private fun looksLikeHeroOrTroopHeaderRow(
        combinedNorm: String,
        rawRest: String,
        current: Long,
        target: Long,
    ): Boolean {
        val heroOrTroopLabel = combinedNorm.contains("nu hoang cung thu") ||
            combinedNorm.contains("vua man di") ||
            combinedNorm.contains("dai quan nguc") ||
            combinedNorm.contains("hoang tu") ||
            combinedNorm.contains("co may cong thanh") && !combinedNorm.contains("dong gop") ||
            combinedNorm == "ho ve"
        if (heroOrTroopLabel) return true
        // Reject tiny ambiguous fractions like "1/40" or "1/401" when there's no verb describing an objective
        val hasActionVerb = combinedNorm.contains("pha") ||
            combinedNorm.contains("thang") ||
            combinedNorm.contains("gianh") ||
            combinedNorm.contains("danh cap") ||
            combinedNorm.contains("cuop") ||
            combinedNorm.contains("thu thap") ||
            combinedNorm.contains("loai bo") ||
            combinedNorm.contains("nang cap") ||
            combinedNorm.contains("dong gop") ||
            combinedNorm.contains("kiem") ||
            combinedNorm.contains("dat giai") ||
            combinedNorm.contains("tieu diet") ||
            combinedNorm.contains("ha guc") ||
            combinedNorm.contains("cuong hoa") ||
            combinedNorm.contains("cung co") ||
            combinedNorm.contains("phong thu") ||
            combinedNorm.contains("destroy") ||
            combinedNorm.contains("win") ||
            combinedNorm.contains("earn") ||
            combinedNorm.contains("steal") ||
            combinedNorm.contains("collect") ||
            combinedNorm.contains("remove") ||
            combinedNorm.contains("upgrade") ||
            combinedNorm.contains("donate")
        if (!hasActionVerb && rawRest.isBlank() && current <= 5L && target in listOf(40L, 401L)) {
            return true
        }
        return false
    }

    private fun extractTargetNumberFromDescription(desc: String): Long? {
        val matches = descriptionTargetRegex.findAll(desc)
            .mapNotNull { parseDigitsStrict(it.groupValues[1]) }
            .filter { it in 2L..2_000_000_000L }
            .toList()
        return matches.maxOrNull()
    }

    private fun stripTrailingOcrDigits(raw: String): String {
        // Strip stray XP/Gem digits ML Kit occasionally appends to the end of a long description line
        // (e.g. "...Thợ xây 2000 50", "...Thợ xây 5000IOp0", "...Trận chiến Thợ xây5000000")
        return raw.replace(
            Regex("""(?:(?:\s+[0-9OoIl|SsPp]{1,10}){1,3}|(?<=[\p{L})])[sS]?[0-9OoIl|]{4,12})\s*$"""),
            "",
        ).trim()
    }

    private fun looksGarbledTitle(raw: String): Boolean {
        val letters = raw.count { it.isLetter() }
        if (letters < 4) return true
        val uniqueChars = raw.lowercase().filter { it.isLetter() }.toSet().size
        return uniqueChars <= 2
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
