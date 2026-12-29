package com.cocauto.helper

import com.cocauto.helper.model.AutoUpgradeConfig
import com.cocauto.helper.model.BotConfig
import com.cocauto.helper.model.BotConfigPresets
import com.cocauto.helper.model.BotRunMode
import com.cocauto.helper.model.ControlBackendMode
import com.cocauto.helper.model.HomeFarmConfig
import com.cocauto.helper.model.QuickPreset
import com.cocauto.helper.model.UpgradeFocusMode
import com.cocauto.helper.model.WallCurrencyMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotConfigPresetsTest {

    @Test
    fun applyPreset_farmWallsOnly_setsPureHomeWallDumpingAndPreservesCustomBridgeAndLoot() {
        val customBase = BotConfig(
            runMode = BotRunMode.QUEST_HUNTER,
            homeFarm = HomeFarmConfig(
                autoAttack = false,
                attackWhenArmyReady = false,
                minGold = 250_000L,
                minElixir = 250_000L,
            ),
            upgrade = AutoUpgradeConfig(
                autoUpgradeBuildings = true,
                autoBuildNewBuildings = true,
                autoUpgradeLab = true,
                autoUpgradeWalls = false,
                minKeepGold = 200_000L,
                minKeepElixir = 200_000L,
                maxWallsPerCycle = 5,
            ),
        ).copy(
            bridge = BotConfig().bridge.copy(mode = ControlBackendMode.LOCAL_ADB_TCP),
        )

        val applied = BotConfigPresets.applyPreset(customBase, QuickPreset.FARM_WALLS_ONLY)

        assertEquals(BotRunMode.HOME_ONLY, applied.runMode)
        assertTrue(applied.homeFarm.autoAttack)
        assertTrue(applied.homeFarm.autoCollectResources)
        // Custom loot filter & bridge mode must stay untouched
        assertFalse(applied.homeFarm.attackWhenArmyReady)
        assertEquals(250_000L, applied.homeFarm.minGold)
        assertEquals(ControlBackendMode.LOCAL_ADB_TCP, applied.bridge.mode)

        // Upgrade flags strictly wall-only with zero reserve and generous batch size
        assertFalse(applied.upgrade.autoUpgradeBuildings)
        assertFalse(applied.upgrade.autoBuildNewBuildings)
        assertFalse(applied.upgrade.autoUpgradeLab)
        assertTrue(applied.upgrade.autoUpgradeWalls)
        assertEquals(0L, applied.upgrade.minKeepGold)
        assertEquals(0L, applied.upgrade.minKeepElixir)
        assertEquals(15, applied.upgrade.maxWallsPerCycle)
        assertEquals(WallCurrencyMode.BOTH, applied.upgrade.wallCurrencyMode)

        // Never switches to Builder Base or pauses for quests
        assertFalse(applied.questGem.enabled)
        assertFalse(applied.questGem.autoSwitchVillageForQuests)
        assertFalse(applied.builderBase.enabled)

        assertEquals(QuickPreset.FARM_WALLS_ONLY, BotConfigPresets.detectActivePreset(applied))
        assertEquals(UpgradeFocusMode.WALLS_ONLY, BotConfigPresets.detectUpgradeFocusMode(applied.upgrade))
        assertEquals("🧱 Chỉ nâng Tường", BotConfigPresets.upgradeStatusPillText(applied.upgrade))
    }

    @Test
    fun allQuickPresets_roundTripThroughDetectActivePreset() {
        val base = BotConfig()
        for (preset in QuickPreset.entries) {
            val applied = BotConfigPresets.applyPreset(base, preset)
            assertEquals("Round-trip failed for $preset", preset, BotConfigPresets.detectActivePreset(applied))
            assertTrue(BotConfigPresets.activeScenarioSummary(applied).isNotBlank())
        }
    }

    @Test
    fun upgradeFocusMode_roundTripsAndReflectsCustomHybridCleanly() {
        val base = AutoUpgradeConfig()
        for (mode in UpgradeFocusMode.entries) {
            val updated = BotConfigPresets.applyUpgradeFocusMode(base, mode)
            assertEquals(mode, BotConfigPresets.detectUpgradeFocusMode(updated))
        }

        // Custom hybrid (HOME_ONLY + BUILDINGS_AND_LAB) reports null preset ("Tùy chỉnh") cleanly
        val hybrid = BotConfig(
            runMode = BotRunMode.HOME_ONLY,
            upgrade = BotConfigPresets.applyUpgradeFocusMode(base, UpgradeFocusMode.BUILDINGS_AND_LAB),
        )
        assertNull(BotConfigPresets.detectActivePreset(hybrid))
        assertEquals("Nhà + Lab", BotConfigPresets.upgradeStatusPillText(hybrid.upgrade))
    }
}
