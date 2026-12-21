package com.cocauto.helper

import com.cocauto.helper.engine.GemQuestPlanner
import com.cocauto.helper.model.GemQuestActionType
import com.cocauto.helper.model.GemQuestItem
import com.cocauto.helper.model.GemQuestSource
import com.cocauto.helper.model.HomeFarmConfig
import com.cocauto.helper.model.NormRect
import com.cocauto.helper.model.QuestGemConfig
import com.cocauto.helper.model.QuestPriorityMode
import com.cocauto.helper.vision.GemQuestParser
import com.cocauto.helper.vision.OcrTextLine
import com.cocauto.helper.vision.ResourceParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GemQuestParserAndPlannerTest {

    @Test
    fun parseQuestsFromOcrLines_extractsExactRealVietnameseProfileScreenIncludingBottomRowAndMergedGems() {
        // Mirrors exact real screenshot of CoC Vietnamese "Hồ sơ của tôi -> Làng Chính -> Thành tích"
        // including wide right progress bars (x=0.75..0.95), merged XP+Gem lines ("1000 20", "2000 250", "500 100"),
        // short left titles ("Thủ quỹ"), and bottom visible row (y=0.94)!
        val ocrLines = listOf(
            // Completed row (no progress fraction -> skipped automatically!)
            OcrTextLine("Hành trình kiếm Tiên dược", NormRect(0.125f, 0.29f, 0.41f, 0.32f)),
            OcrTextLine("Đánh cắp 100 000 000 tiên dược", NormRect(0.125f, 0.33f, 0.39f, 0.355f)),
            OcrTextLine("Tổng số Tiên dược cướp được: 181 639 282", NormRect(0.64f, 0.32f, 0.88f, 0.345f)),

            // Row 1: Anh hùng Trộm cướp (HOME_LOOT_DARK_ELIXIR), merged XP 1000 + Gem 20
            OcrTextLine("Anh hùng Trộm cướp", NormRect(0.125f, 0.42f, 0.34f, 0.45f)),
            OcrTextLine("Đánh cắp 1 000 000 Hắc Tiên dược", NormRect(0.125f, 0.455f, 0.41f, 0.48f)),
            OcrTextLine("PHẦN THƯỞNG:", NormRect(0.58f, 0.42f, 0.70f, 0.44f)),
            OcrTextLine("1000 20", NormRect(0.60f, 0.455f, 0.72f, 0.485f)),
            OcrTextLine("723650/1000000", NormRect(0.75f, 0.44f, 0.95f, 0.47f)),

            // Row 2: Mùa giải Thành công (SEASON_POINTS), merged XP 2000 + Gem 250
            OcrTextLine("Mùa giải Thành công", NormRect(0.125f, 0.54f, 0.35f, 0.57f)),
            OcrTextLine("Kiếm 50000 điểm trong Thử thách Mùa giải", NormRect(0.125f, 0.575f, 0.48f, 0.60f)),
            OcrTextLine("2000 250", NormRect(0.60f, 0.575f, 0.72f, 0.605f)),
            OcrTextLine("20555/50000", NormRect(0.75f, 0.56f, 0.95f, 0.59f)),

            // Row 3: Gọn gàng và Sạch sẽ (CLEAR_OBSTACLES), separate XP 1000 & Gem 20
            OcrTextLine("Gọn gàng và Sạch sẽ", NormRect(0.125f, 0.66f, 0.36f, 0.69f)),
            OcrTextLine("Loại bỏ 500 chướng ngại vật (cây cối, đá, bụi cây)", NormRect(0.125f, 0.695f, 0.49f, 0.72f)),
            OcrTextLine("1000", NormRect(0.60f, 0.695f, 0.66f, 0.725f)),
            OcrTextLine("20", NormRect(0.69f, 0.695f, 0.73f, 0.725f)),
            OcrTextLine("249/500", NormRect(0.75f, 0.68f, 0.95f, 0.71f)),

            // Row 4: Thủ quỹ (COLLECT_TREASURY) right near bottom edge y=0.94, merged XP 500 + Gem 100
            OcrTextLine("Thủ quỹ", NormRect(0.125f, 0.915f, 0.21f, 0.945f)),
            OcrTextLine("Thu thập 15 000 000 vàng từ Ngân khố", NormRect(0.125f, 0.95f, 0.43f, 0.975f)),
            OcrTextLine("500 100", NormRect(0.60f, 0.945f, 0.73f, 0.975f)),
            OcrTextLine("5547008/15000000", NormRect(0.75f, 0.935f, 0.955f, 0.965f)),
        )

        val quests = GemQuestParser.parseQuestsFromOcrLines(ocrLines, GemQuestSource.HOME_ACHIEVEMENT)
        assertEquals(4, quests.size)

        val heist = quests.first { it.title.contains("Trộm cướp") }
        assertEquals(GemQuestActionType.HOME_LOOT_DARK_ELIXIR, heist.actionType)
        assertEquals(723650L, heist.currentProgress)
        assertEquals(1_000_000L, heist.targetProgress)
        assertEquals(72, heist.progressPercent)
        assertEquals(20, heist.gemReward)

        val season = quests.first { it.title.contains("Mùa giải") }
        assertEquals(GemQuestActionType.SEASON_POINTS, season.actionType)
        assertEquals(20555L, season.currentProgress)
        assertEquals(50_000L, season.targetProgress)
        assertEquals(250, season.gemReward)

        val tidy = quests.first { it.title.contains("Gọn gàng") }
        assertEquals(GemQuestActionType.CLEAR_OBSTACLES, tidy.actionType)
        assertEquals(249L, tidy.currentProgress)
        assertEquals(500L, tidy.targetProgress)
        assertEquals(20, tidy.gemReward)

        val treasurer = quests.first { it.title.contains("Thủ quỹ") }
        assertEquals(GemQuestActionType.COLLECT_TREASURY, treasurer.actionType)
        assertEquals(5_547_008L, treasurer.currentProgress)
        assertEquals(15_000_000L, treasurer.targetProgress)
        assertEquals(100, treasurer.gemReward)
    }

    @Test
    fun parseGemNumberFromRewardLine_handlesMergedXpAndGemPairsCleanly() {
        assertEquals(20, GemQuestParser.parseGemNumberFromRewardLine("1000 20"))
        assertEquals(250, GemQuestParser.parseGemNumberFromRewardLine("2000 250"))
        assertEquals(100, GemQuestParser.parseGemNumberFromRewardLine("500 100"))
        assertEquals(5, GemQuestParser.parseGemNumberFromRewardLine("10 5"))
        assertEquals(20, GemQuestParser.parseGemNumberFromRewardLine("1 000 20"))
        assertEquals(1000, GemQuestParser.parseGemNumberFromRewardLine("1 000"))
        assertEquals(1000, GemQuestParser.parseGemNumberFromRewardLine("5000 1 000"))
        assertEquals(1000, GemQuestParser.parseGemNumberFromRewardLine("5 000 1 000"))
        assertEquals(2000, GemQuestParser.parseGemNumberFromRewardLine("10 000 2 000"))
    }

    @Test
    fun classifyQuestAction_distinguishesResourceSpecificAndManualAchievements() {
        assertEquals(
            GemQuestActionType.HOME_LOOT_GOLD,
            GemQuestParser.classifyQuestAction("Cướp vàng", "Đánh cắp 100 000 000 vàng", GemQuestSource.HOME_ACHIEVEMENT),
        )
        assertEquals(
            GemQuestActionType.HOME_LOOT_ELIXIR,
            GemQuestParser.classifyQuestAction("Hành trình kiếm Tiên dược", "Đánh cắp 100 000 000 tiên dược", GemQuestSource.HOME_ACHIEVEMENT),
        )
        assertEquals(
            GemQuestActionType.HOME_LOOT_DARK_ELIXIR,
            GemQuestParser.classifyQuestAction("Anh hùng Trộm cướp", "Đánh cắp 1 000 000 Hắc Tiên dược", GemQuestSource.HOME_ACHIEVEMENT),
        )
        assertEquals(
            GemQuestActionType.UPGRADE_BUILDING,
            GemQuestParser.classifyQuestAction("Xây dựng Đế chế", "Nâng cấp Hội Thành lên cấp 4", GemQuestSource.HOME_ACHIEVEMENT),
        )
        assertEquals(
            GemQuestActionType.BUILDER_BATTLE,
            GemQuestParser.classifyQuestAction("Bậc thầy Căn cứ Thợ xây", "Phá hủy 100 Nhà Thợ Xây trong Trận chiến Căn cứ Thợ xây", GemQuestSource.BUILDER_ACHIEVEMENT),
        )
        assertEquals(
            GemQuestActionType.MANUAL_ONLY,
            GemQuestParser.classifyQuestAction("Quán quân Trò chơi", "Kiếm 10000 điểm trong Trò chơi Hội", GemQuestSource.HOME_ACHIEVEMENT),
        )
        assertEquals(
            GemQuestActionType.MANUAL_ONLY,
            GemQuestParser.classifyQuestAction("Bất khả xâm phạm", "Phòng thủ thành công trước 10 đợt tấn công", GemQuestSource.HOME_ACHIEVEMENT),
        )
        assertEquals(
            GemQuestActionType.MANUAL_ONLY,
            GemQuestParser.classifyQuestAction("Tiêu diệt hết bọn Yêu tinh!", "Giành được 200 Sao trên Bản đồ Chiến dịch", GemQuestSource.HOME_ACHIEVEMENT),
        )
        assertEquals(
            GemQuestActionType.MANUAL_ONLY,
            GemQuestParser.classifyQuestAction("Chủ nghĩa tư bản hung hãn", "Cướp được 250 000 Vàng Kinh đô trong các lượt tấn công đột kích", GemQuestSource.HOME_ACHIEVEMENT),
        )
        assertEquals(
            GemQuestActionType.MANUAL_ONLY,
            GemQuestParser.classifyQuestAction("Bạn trong hoạn nạn", "Đóng góp 100 lực lượng tiếp viện cho Hội Thành", GemQuestSource.HOME_ACHIEVEMENT),
        )
        assertEquals(
            GemQuestActionType.MANUAL_ONLY,
            GemQuestParser.classifyQuestAction("Bậc thầy Giải đấu", "Đạt Giải đấu Chiến binh điện 32", GemQuestSource.HOME_ACHIEVEMENT),
        )
    }

    @Test
    fun parseQuestsFromOcrLines_normalizesGarbledTitlesAndFixesClippedTargetsUsingDescription() {
        val ocrLines = listOf(
            // Real garbled ML Kit title "Ke digt SÜNg Coi" -> normalized cleanly to "Kẻ diệt Súng cối"!
            OcrTextLine("Ke digt SÜNg Coi", NormRect(0.125f, 0.30f, 0.36f, 0.33f)),
            OcrTextLine("Phá hủy 5000 Súng cối trong các Trận chiến nhiều người chơi.", NormRect(0.125f, 0.335f, 0.52f, 0.36f)),
            OcrTextLine("1000 20", NormRect(0.60f, 0.33f, 0.72f, 0.36f)),
            OcrTextLine("1092/5000", NormRect(0.75f, 0.32f, 0.94f, 0.35f)),

            // Real clipped target "8/150" on Thủ quỹ whose description says "15 000 000" -> target auto-repaired!
            OcrTextLine("Thủ quỹ", NormRect(0.125f, 0.50f, 0.25f, 0.53f)),
            OcrTextLine("Thu thập 15 000 000 vàng từ Ngân khố", NormRect(0.125f, 0.535f, 0.45f, 0.56f)),
            OcrTextLine("500 100", NormRect(0.60f, 0.53f, 0.72f, 0.56f)),
            OcrTextLine("8/150", NormRect(0.75f, 0.52f, 0.94f, 0.55f)),

            // Real Builder Base quest inside unified Profile list -> auto-tagged BUILDER_ACHIEVEMENT!
            OcrTextLine("Tàn phá Hội trường", NormRect(0.125f, 0.70f, 0.36f, 0.73f)),
            OcrTextLine("Phá hủy 2000 Hội trường Thợ xây trong các Trận chiến Thợ xây", NormRect(0.125f, 0.735f, 0.54f, 0.76f)),
            OcrTextLine("2000 50", NormRect(0.60f, 0.73f, 0.72f, 0.76f)),
            OcrTextLine("209/2000", NormRect(0.75f, 0.72f, 0.94f, 0.75f)),
        )

        val quests = GemQuestParser.parseQuestsFromOcrLines(ocrLines, GemQuestSource.HOME_ACHIEVEMENT)
        assertEquals(3, quests.size)

        val mortar = quests.first { it.id == "ACH:mortar_mauler" }
        assertEquals("Kẻ diệt Súng cối", mortar.title)
        assertEquals(1092L, mortar.currentProgress)
        assertEquals(5000L, mortar.targetProgress)
        assertEquals(20, mortar.gemReward)

        val treasurer = quests.first { it.id == "ACH:treasurer" }
        assertEquals(15_000_000L, treasurer.targetProgress)
        assertEquals(100, treasurer.gemReward)

        val bbHall = quests.first { it.id == "ACH:bb_destroy_halls" }
        assertEquals(GemQuestSource.BUILDER_ACHIEVEMENT, bbHall.source)
        assertEquals(GemQuestActionType.BUILDER_BATTLE, bbHall.actionType)
    }

    @Test
    fun sequentialQueue_respectsPinCustomOrderAndTemporaryCooldownStepAside() {
        val heist = GemQuestItem(
            id = "HOME:heist",
            title = "Anh hùng Trộm cướp",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_LOOT_DARK_ELIXIR,
            currentProgress = 723650,
            targetProgress = 1_000_000,
            gemReward = 20,
        )
        val tidy = GemQuestItem(
            id = "HOME:tidy",
            title = "Gọn gàng và Sạch sẽ",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.CLEAR_OBSTACLES,
            currentProgress = 249,
            targetProgress = 500,
            gemReward = 20,
        )
        val treasurer = GemQuestItem(
            id = "HOME:treasurer",
            title = "Thủ quỹ",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.COLLECT_TREASURY,
            currentProgress = 5_547_008,
            targetProgress = 15_000_000,
            gemReward = 100,
        )
        val quests = listOf(treasurer, tidy, heist)
        val now = 1_000_000L

        // 1. Default CLOSEST_TO_COMPLETION picks heist (72%)
        val baseCfg = QuestGemConfig(questPriorityMode = QuestPriorityMode.CLOSEST_TO_COMPLETION)
        assertEquals("HOME:heist", GemQuestPlanner.pickActiveTarget(quests, baseCfg, nowMs = now)?.id)

        // 2. Pinning tidy locks it at #1 despite lower % (49% < 72%)!
        val pinnedCfg = baseCfg.copy(pinnedQuestId = "HOME:tidy")
        assertEquals("HOME:tidy", GemQuestPlanner.pickActiveTarget(quests, pinnedCfg, nowMs = now)?.id)

        // 3. If pinned tidy enters temporary cooldown (0 obstacles on map), bot seamlessly steps aside to heist (#2)!
        val cooldowns = mapOf("HOME:tidy" to now + 600_000L)
        assertEquals("HOME:heist", GemQuestPlanner.pickActiveTarget(quests, pinnedCfg, cooldowns, nowMs = now)?.id)

        // 4. Once cooldown expires, pinned tidy automatically resumes as #1!
        assertEquals("HOME:tidy", GemQuestPlanner.pickActiveTarget(quests, pinnedCfg, cooldowns, nowMs = now + 700_000L)?.id)

        // 5. Custom sequential order [treasurer, tidy, heist] strictly follows user order!
        val orderedCfg = baseCfg.copy(customQuestOrder = listOf("HOME:treasurer", "HOME:tidy", "HOME:heist"))
        val ranked = GemQuestPlanner.rankQuests(quests, orderedCfg, nowMs = now)
        assertEquals(listOf("HOME:treasurer", "HOME:tidy", "HOME:heist"), ranked.map { it.id })
    }

    @Test
    fun tailoredHomeFarmConfig_adaptsLootFilterForDarkElixirGoldAndFullBattleQuests() {
        val baseFarm = HomeFarmConfig(
            attackWhenArmyReady = true,
            minGold = 100_000L,
            minElixir = 100_000L,
            minDarkElixir = 0L,
            earlySurrenderWhenTroopsEmpty = true,
        )
        val questCfg = QuestGemConfig(darkElixirQuestMinLoot = 600L, goldElixirQuestMinLoot = 180_000L)

        val deQuest = GemQuestItem(
            id = "HOME:heist",
            title = "Anh hùng Trộm cướp",
            actionType = GemQuestActionType.HOME_LOOT_DARK_ELIXIR,
            currentProgress = 723650,
            targetProgress = 1_000_000,
        )
        val (deFarm, deBanner) = GemQuestPlanner.buildTailoredHomeFarmConfig(
            base = baseFarm,
            questConfig = questCfg,
            activeTarget = deQuest,
            isQuestHunterMode = true,
        )
        assertFalse(deFarm.attackWhenArmyReady)
        assertEquals(600L, deFarm.minDarkElixir)
        assertEquals(0L, deFarm.minGold)
        assertFalse(deFarm.earlySurrenderWhenTroopsEmpty)
        assertNotNull(deBanner)

        val bbQuest = GemQuestItem(
            id = "BB:hall",
            title = "Tàn phá Hội trường Thợ xây",
            description = "Phá hủy 100 Hội trường Thợ xây",
            source = GemQuestSource.BUILDER_ACHIEVEMENT,
            actionType = GemQuestActionType.BUILDER_BATTLE,
            currentProgress = 45,
            targetProgress = 100,
        )
        assertTrue(GemQuestPlanner.needsFullDestructionBuilderAttack(bbQuest))
    }

    @Test
    fun regularObstacleMatcher_acceptsTreesBushesRocksAndProtectsSpecialEventObstacles() {
        assertTrue(ResourceParser.isRegularClearableObstacleText("Cây thông"))
        assertTrue(ResourceParser.isRegularClearableObstacleText("Bụi cây"))
        assertTrue(ResourceParser.isRegularClearableObstacleText("Thân cây"))
        assertTrue(ResourceParser.isRegularClearableObstacleText("Nấm"))
        assertTrue(ResourceParser.isRegularClearableObstacleText("Tảng đá"))
        assertTrue(ResourceParser.isRegularClearableObstacleText("Hộp Ngọc"))

        // Special collector / seasonal event obstacles MUST NEVER be cleared!
        assertFalse(ResourceParser.isRegularClearableObstacleText("Bánh kỷ niệm 14 năm"))
        assertFalse(ResourceParser.isRegularClearableObstacleText("14th Clashiversary Cake"))
        assertFalse(ResourceParser.isRegularClearableObstacleText("Cây Giáng sinh 2025"))
        assertFalse(ResourceParser.isRegularClearableObstacleText("Halloween Cauldron"))
        assertFalse(ResourceParser.isRegularClearableObstacleText("Tượng rồng đặc biệt"))
    }

    @Test
    fun parserAndPlanner_stripGluedXpDigitsPreserveQuestsOnEmptyScanAndKeepBuilderTrophiesFullAttack() {
        // Real OCR artifact from device: "...trong các Trận chiến Thợ xây5000000" + reward "5000 1 000"
        val ocrLines = listOf(
            OcrTextLine("Vô địch Căn cứ Thợ xây", NormRect(0.125f, 0.40f, 0.38f, 0.43f)),
            OcrTextLine("Giành được tổng cộng 3000 chiến tích trong các Trận chiến Thợ xây5000000", NormRect(0.125f, 0.435f, 0.56f, 0.46f)),
            OcrTextLine("5000 1 000", NormRect(0.58f, 0.435f, 0.72f, 0.465f)),
            OcrTextLine("1734/3000", NormRect(0.75f, 0.42f, 0.94f, 0.45f)),
        )
        val parsed = GemQuestParser.parseQuestsFromOcrLines(ocrLines, GemQuestSource.HOME_ACHIEVEMENT)
        assertEquals(1, parsed.size)
        val bbTrophies = parsed.first()
        assertEquals("ACH:bb_trophies_stars", bbTrophies.id)
        assertFalse(bbTrophies.description.endsWith("5000000"))
        assertEquals(1000, bbTrophies.gemReward)
        assertTrue(GemQuestPlanner.needsFullDestructionBuilderAttack(bbTrophies))

        // Safety guard: an empty failed scan MUST NEVER wipe previously saved quests!
        val mergedAfterFailedScan = GemQuestParser.mergeDetectedQuests(
            existing = parsed,
            fresh = emptyList(),
            scannedSources = setOf(GemQuestSource.HOME_ACHIEVEMENT, GemQuestSource.BUILDER_ACHIEVEMENT),
        )
        assertEquals(1, mergedAfterFailedScan.size)
        assertEquals("ACH:bb_trophies_stars", mergedAfterFailedScan.first().id)
    }
}
