package com.cocauto.helper

import com.cocauto.helper.engine.GemQuestPlanner
import com.cocauto.helper.model.GemQuestActionType
import com.cocauto.helper.model.GemQuestItem
import com.cocauto.helper.model.GemQuestSource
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
    fun parseQuestsFromOcrLines_extractsRealVietnameseAchievementsWithRightmostGemReward() {
        // Mirrors exact real layout captured from CoC Vietnamese "Hồ sơ của tôi -> Thành tích"
        val ocrLines = listOf(
            // Row 1: Clan War League (MANUAL_ONLY) - XP 200, Gem 20, progress 0/20
            OcrTextLine("HUYỀN THOẠI GIẢI ĐẤU CHIẾN TRANH", NormRect(0.25f, 0.25f, 0.52f, 0.28f)),
            OcrTextLine("Giành được 20 Sao cho hội của bạn trong các trận Giải đấu Chiến tranh", NormRect(0.25f, 0.285f, 0.54f, 0.31f)),
            OcrTextLine("PHẦN THƯỞNG:", NormRect(0.55f, 0.25f, 0.65f, 0.275f)),
            OcrTextLine("200", NormRect(0.57f, 0.28f, 0.61f, 0.31f)),
            OcrTextLine("20", NormRect(0.63f, 0.28f, 0.66f, 0.31f)),
            OcrTextLine("0/20", NormRect(0.71f, 0.28f, 0.80f, 0.31f)),

            // Row 2: Unbreakable / Defense (MANUAL_ONLY) - XP 10, Gem 5, progress 0/10
            OcrTextLine("BẤT KHẢ XÂM PHẠM", NormRect(0.25f, 0.48f, 0.45f, 0.51f)),
            OcrTextLine("Phòng thủ thành công trước 10 đợt tấn công", NormRect(0.25f, 0.515f, 0.52f, 0.54f)),
            OcrTextLine("10", NormRect(0.57f, 0.50f, 0.60f, 0.53f)),
            OcrTextLine("5", NormRect(0.63f, 0.50f, 0.65f, 0.53f)),
            OcrTextLine("0/10", NormRect(0.71f, 0.50f, 0.80f, 0.53f)),

            // Row 3: Sweet Victory (HOME_BATTLE) - XP 10, Gem 5, progress 73/75 (97%!)
            OcrTextLine("CHIẾN THẮNG NGỌT NGÀO!", NormRect(0.25f, 0.60f, 0.48f, 0.63f)),
            OcrTextLine("Kiếm được tổng cộng 75 chiến tích trong các Trận chiến nhiều người chơi.", NormRect(0.25f, 0.635f, 0.54f, 0.66f)),
            OcrTextLine("10", NormRect(0.57f, 0.62f, 0.60f, 0.65f)),
            OcrTextLine("5", NormRect(0.63f, 0.62f, 0.65f, 0.65f)),
            OcrTextLine("73/75", NormRect(0.71f, 0.62f, 0.80f, 0.65f)),

            // Row 4: Conqueror (HOME_BATTLE) - XP 100, Gem 10, progress 154/250 (61%)
            OcrTextLine("KẺ CHINH PHỤC", NormRect(0.25f, 0.72f, 0.44f, 0.75f)),
            OcrTextLine("Thắng 250 Trận chiến nhiều người chơi.", NormRect(0.25f, 0.755f, 0.50f, 0.78f)),
            OcrTextLine("100", NormRect(0.57f, 0.74f, 0.61f, 0.77f)),
            OcrTextLine("10", NormRect(0.63f, 0.74f, 0.66f, 0.77f)),
            OcrTextLine("154/250", NormRect(0.71f, 0.74f, 0.80f, 0.77f)),
        )

        val quests = GemQuestParser.parseQuestsFromOcrLines(ocrLines, GemQuestSource.HOME_ACHIEVEMENT)
        assertEquals(4, quests.size)

        val cwl = quests.first { it.title.contains("HUYỀN THOẠI") }
        assertEquals(GemQuestActionType.MANUAL_ONLY, cwl.actionType)
        assertEquals(20, cwl.gemReward) // Rightmost Gem=20, NOT XP=200!

        val def = quests.first { it.title.contains("BẤT KHẢ") }
        assertEquals(GemQuestActionType.MANUAL_ONLY, def.actionType)
        assertEquals(5, def.gemReward)

        val sweet = quests.first { it.title.contains("NGỌT NGÀO") }
        assertEquals(GemQuestActionType.HOME_BATTLE, sweet.actionType)
        assertEquals(73L, sweet.currentProgress)
        assertEquals(75L, sweet.targetProgress)
        assertEquals(97, sweet.progressPercent)
        assertEquals(5, sweet.gemReward)

        val conqueror = quests.first { it.title.contains("CHINH PHỤC") }
        assertEquals(GemQuestActionType.HOME_BATTLE, conqueror.actionType)
        assertEquals(154L, conqueror.currentProgress)
        assertEquals(250L, conqueror.targetProgress)
        assertEquals(10, conqueror.gemReward)
    }

    @Test
    fun classifyQuestAction_identifiesObstaclesBuilderBaseAndCollectCorrectly() {
        assertEquals(
            GemQuestActionType.CLEAR_OBSTACLES,
            GemQuestParser.classifyQuestAction("Người dọn vườn", "Loại bỏ 50 chướng ngại vật (cây cối, đá, bụi rậm)", GemQuestSource.HOME_ACHIEVEMENT),
        )
        assertEquals(
            GemQuestActionType.BUILDER_BATTLE,
            GemQuestParser.classifyQuestAction("Bậc thầy Căn cứ Thợ xây", "Phá hủy 100 Nhà Thợ Xây trong Trận chiến Căn cứ Thợ xây", GemQuestSource.BUILDER_ACHIEVEMENT),
        )
        assertEquals(
            GemQuestActionType.COLLECT_RESOURCES,
            GemQuestParser.classifyQuestAction("Thu hoạch nhanh", "Thu thập 200.000 Vàng từ Mỏ Vàng", GemQuestSource.SEASON_CHALLENGE),
        )
        assertEquals(
            GemQuestActionType.MANUAL_ONLY,
            GemQuestParser.classifyQuestAction("Quán quân Trò chơi", "Kiếm 10000 điểm trong Trò chơi Hội", GemQuestSource.HOME_ACHIEVEMENT),
        )
    }

    @Test
    fun gemQuestPlanner_prioritizesClosestAndRespectsCustomTogglesAndCrossVillage() {
        val nearDoneHome = GemQuestItem(
            id = "HOME:sweet",
            title = "Chiến thắng ngọt ngào!",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.HOME_BATTLE,
            currentProgress = 73,
            targetProgress = 75,
            gemReward = 5,
        )
        val highGemBuilder = GemQuestItem(
            id = "BB:master",
            title = "Chiến binh Thợ xây",
            source = GemQuestSource.BUILDER_ACHIEVEMENT,
            actionType = GemQuestActionType.BUILDER_BATTLE,
            currentProgress = 80,
            targetProgress = 100,
            gemReward = 250,
        )
        val manualClan = GemQuestItem(
            id = "HOME:clan",
            title = "Quán quân Trò chơi",
            source = GemQuestSource.HOME_ACHIEVEMENT,
            actionType = GemQuestActionType.MANUAL_ONLY,
            currentProgress = 9900,
            targetProgress = 10000,
            gemReward = 50,
        )
        val quests = listOf(manualClan, highGemBuilder, nearDoneHome)

        // Default CLOSEST_TO_COMPLETION skips MANUAL_ONLY (99%) and selects 73/75 (97%)!
        val defaultCfg = QuestGemConfig(questPriorityMode = QuestPriorityMode.CLOSEST_TO_COMPLETION)
        val topDefault = GemQuestPlanner.pickActiveTarget(quests, defaultCfg)
        assertNotNull(topDefault)
        assertEquals("HOME:sweet", topDefault!!.id)
        assertTrue(GemQuestPlanner.shouldBoostHomeAttack(topDefault, defaultCfg))
        assertFalse(GemQuestPlanner.shouldSwitchToBuilderBase(topDefault, defaultCfg))

        // Switching to HIGHEST_GEM_REWARD selects the +250 Gem Builder Base quest & triggers cross-village!
        val highGemCfg = defaultCfg.copy(questPriorityMode = QuestPriorityMode.HIGHEST_GEM_REWARD)
        val topGem = GemQuestPlanner.pickActiveTarget(quests, highGemCfg)
        assertEquals("BB:master", topGem?.id)
        assertTrue(GemQuestPlanner.shouldSwitchToBuilderBase(topGem, highGemCfg))

        // User disables the #1 quest individually -> falls back cleanly to #2!
        val disabledCfg = defaultCfg.copy(disabledQuestIds = setOf("HOME:sweet"))
        val afterDisable = GemQuestPlanner.pickActiveTarget(quests, disabledCfg)
        assertEquals("BB:master", afterDisable?.id)
    }

    @Test
    fun regularObstacleMatcher_acceptsTreesBushesAndProtectsSpecialEventObstacles() {
        assertTrue(ResourceParser.isRegularClearableObstacleText("Cây thông"))
        assertTrue(ResourceParser.isRegularClearableObstacleText("Bụi rậm"))
        assertTrue(ResourceParser.isRegularClearableObstacleText("Thân cây"))
        assertTrue(ResourceParser.isRegularClearableObstacleText("Nấm"))
        assertTrue(ResourceParser.isRegularClearableObstacleText("Mushroom"))
        assertTrue(ResourceParser.isRegularClearableObstacleText("Hộp Ngọc"))

        // Special collector / seasonal event obstacles MUST NEVER be cleared!
        assertFalse(ResourceParser.isRegularClearableObstacleText("Bánh kỷ niệm 14 năm"))
        assertFalse(ResourceParser.isRegularClearableObstacleText("14th Clashiversary Cake"))
        assertFalse(ResourceParser.isRegularClearableObstacleText("Cây Giáng sinh 2025"))
        assertFalse(ResourceParser.isRegularClearableObstacleText("Halloween Cauldron"))
        assertFalse(ResourceParser.isRegularClearableObstacleText("Tượng rồng đặc biệt"))
    }
}
