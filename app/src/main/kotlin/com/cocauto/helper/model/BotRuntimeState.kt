package com.cocauto.helper.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class BotRunStatus(val label: String) {
    STOPPED("Đã dừng"),
    RUNNING("Đang chạy"),
    PAUSED("Tạm dừng"),
    WAITING_GAME("Đang chờ mở CoC"),
    CALIBRATING("Đang hiệu chỉnh"),
}

enum class GameScreenState(val label: String) {
    NOT_IN_GAME("Ngoài game"),
    LOADING("Đang tải"),
    DISCONNECTED_DIALOG("Mất kết nối / Tải lại"),
    PERSONAL_BREAK("Giới hạn chơi / Nghỉ"),
    HOME_VILLAGE("Nhà Chính"),
    BUILDER_BASE("Nhà Thợ Xây"),
    ATTACK_MENU("Menu Đánh"),
    SEARCHING_CLOUDS("Đang tìm nhà (Mây)"),
    BATTLE_SCOUT("Đang soi nhà địch"),
    BATTLE_ACTIVE("Đang trong trận"),
    BATTLE_SUMMARY("Tổng kết trận"),
    BUILDER_SUGGESTIONS_OPEN("Gợi ý Thợ xây"),
    LAB_MENU_OPEN("Phòng thí nghiệm"),
    QUEST_MENU_OPEN("Nhiệm vụ / Nhận Gem"),
    POPUP_DIALOG("Hộp thoại thông báo"),
    UNKNOWN("Chưa xác định"),
}

enum class CurrencyType {
    GOLD,
    ELIXIR,
    DARK_ELIXIR,
    GEMS,
    UNKNOWN,
}

enum class LogLevel {
    INFO,
    SUCCESS,
    WARN,
    ERROR,
}

@Serializable
data class LootReading(
    val gold: Long = 0L,
    val elixir: Long = 0L,
    val darkElixir: Long = 0L,
    val rawText: String = "",
) {
    val combinedGoldElixir: Long get() = gold + elixir
    val isValid: Boolean get() = gold > 0L || elixir > 0L || darkElixir > 0L
}

@Serializable
data class HomeResources(
    val gold: Long = 0L,
    val elixir: Long = 0L,
    val darkElixir: Long = 0L,
)

@Serializable
data class StorageFillLevels(
    val goldPercent: Int = 0,
    val elixirPercent: Int = 0,
    val darkElixirPercent: Int = 0,
)

@Serializable
data class BuilderStatus(
    val freeBuilders: Int = 0,
    val totalBuilders: Int = 0,
) {
    val isValid: Boolean get() = totalBuilders in 1..7 && freeBuilders in 0..totalBuilders
}

data class UpgradeCandidate(
    val name: String,
    val cost: Long,
    val currency: CurrencyType,
    val tapPoint: NormPoint,
    val isWall: Boolean = false,
    val isNewBuilding: Boolean = false,
    val durationSeconds: Long = Long.MAX_VALUE,
    val isUnaffordableRed: Boolean = false,
) {
    val hasKnownDuration: Boolean get() = durationSeconds in 0L..(365L * 86_400L)
}

data class BotLogEntry(
    val timestampMs: Long = System.currentTimeMillis(),
    val level: LogLevel = LogLevel.INFO,
    val message: String,
) {
    fun formattedTime(): String {
        val formatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        return formatter.format(Date(timestampMs))
    }
}

@Serializable
data class SessionStats(
    val startedAtMs: Long = 0L,
    val attacksCompleted: Int = 0,
    val builderBaseAttacks: Int = 0,
    val basesSkipped: Int = 0,
    val estimatedGoldLooted: Long = 0L,
    val estimatedElixirLooted: Long = 0L,
    val estimatedDarkElixirLooted: Long = 0L,
    val buildingsBuilt: Int = 0,
    val buildingsUpgraded: Int = 0,
    val wallsUpgraded: Int = 0,
    val labUpgradesStarted: Int = 0,
    val questsClaimed: Int = 0,
    val gemsEarned: Int = 0,
    val obstaclesCleared: Int = 0,
    val reconnectRecoveries: Int = 0,
    val lastHomeResources: HomeResources = HomeResources(),
    val lastStorageFill: StorageFillLevels = StorageFillLevels(),
    val lastBuilderStatus: BuilderStatus = BuilderStatus(),
    val lastScannedLoot: LootReading = LootReading(),
)

data class BotRuntimeSnapshot(
    val status: BotRunStatus = BotRunStatus.STOPPED,
    val screenState: GameScreenState = GameScreenState.UNKNOWN,
    val currentAction: String = "Sẵn sàng — bấm Bắt đầu Auto để chạy",
    val lastStopReason: String = "",
    val lastStopIsError: Boolean = false,
    val foregroundPackage: String = "",
    val bridgeConnected: Boolean = false,
    val bridgeStatusText: String = "Đang chờ tự động kết nối ADB...",
    val activeBridgeLabel: String = "",
    val networkTypeLabel: String = "",
    val accessibilityConnected: Boolean = false,
    val mediaProjectionReady: Boolean = false,
    val calibrationOverlayVisible: Boolean = false,
    val floatingHudVisible: Boolean = false,
    val blackScreenActive: Boolean = false,
    val stats: SessionStats = SessionStats(),
    val detectedQuests: List<GemQuestItem> = emptyList(),
    val activeQuestTarget: GemQuestItem? = null,
    val questCooldownUntilMs: Map<String, Long> = emptyMap(),
    val questCooldownReasons: Map<String, String> = emptyMap(),
    val completedQuestTitlesSession: List<String> = emptyList(),
    val activeQuestBaselineProgress: Map<String, Long> = emptyMap(),
    val questActionsSinceLastCheck: Int = 0,
    val lastQuestScanAtMs: Long = 0L,
    val questScanInProgress: Boolean = false,
    val lastOcrTestSummary: String = "",
)

/**
 * Process-wide reactive state store coordinating UI, Foreground Service, Accessibility Service,
 * Floating HUD, and Bot Engines without fragile Intent broadcast polling.
 */
object BotStateStore {
    private const val MAX_LOGS = 250

    private val _runtime = MutableStateFlow(BotRuntimeSnapshot())
    val runtime: StateFlow<BotRuntimeSnapshot> = _runtime.asStateFlow()

    private val _config = MutableStateFlow(BotConfig())
    val config: StateFlow<BotConfig> = _config.asStateFlow()

    private val _calibration = MutableStateFlow(CalibrationProfile())
    val calibration: StateFlow<CalibrationProfile> = _calibration.asStateFlow()

    private val _logs = MutableStateFlow<List<BotLogEntry>>(emptyList())
    val logs: StateFlow<List<BotLogEntry>> = _logs.asStateFlow()

    fun updateConfig(newConfig: BotConfig) {
        _config.value = newConfig
    }

    fun updateCalibration(newCalibration: CalibrationProfile) {
        _calibration.value = newCalibration
    }

    fun updateRuntime(transform: (BotRuntimeSnapshot) -> BotRuntimeSnapshot) {
        _runtime.update(transform)
    }

    @Volatile
    private var statsPersistListener: ((SessionStats) -> Unit)? = null

    @Volatile
    private var questsPersistListener: ((List<GemQuestItem>) -> Unit)? = null

    fun setStatsPersistListener(listener: (SessionStats) -> Unit) {
        statsPersistListener = listener
    }

    fun setQuestsPersistListener(listener: (List<GemQuestItem>) -> Unit) {
        questsPersistListener = listener
    }

    fun hydrateDetectedQuests(saved: List<GemQuestItem>, activeTarget: GemQuestItem? = null) {
        if (saved.isEmpty()) return
        _runtime.update { current ->
            if (current.detectedQuests.isNotEmpty()) {
                current
            } else {
                current.copy(
                    detectedQuests = saved,
                    activeQuestTarget = activeTarget ?: current.activeQuestTarget,
                    lastQuestScanAtMs = saved.maxOfOrNull { it.lastSeenAtMs } ?: current.lastQuestScanAtMs,
                )
            }
        }
    }

    fun updateDetectedQuests(
        quests: List<GemQuestItem>,
        activeTarget: GemQuestItem?,
        scannedAtMs: Long = System.currentTimeMillis(),
    ) {
        _runtime.update { current ->
            val updatedBaselines = current.activeQuestBaselineProgress.toMutableMap()
            for (q in quests) {
                if (q.id !in updatedBaselines) {
                    updatedBaselines[q.id] = q.currentProgress
                } else if (q.currentProgress < (updatedBaselines[q.id] ?: 0L)) {
                    // Quest advanced to next star tier (or progress reset) -> refresh baseline
                    updatedBaselines[q.id] = q.currentProgress
                }
            }
            current.copy(
                detectedQuests = quests,
                activeQuestTarget = activeTarget,
                activeQuestBaselineProgress = updatedBaselines,
                lastQuestScanAtMs = if (quests.isNotEmpty() || scannedAtMs > 0L) scannedAtMs else current.lastQuestScanAtMs,
            )
        }
        runCatching { questsPersistListener?.invoke(quests) }
    }

    fun setQuestCooldown(questId: String, durationMs: Long, reason: String) {
        val until = System.currentTimeMillis() + durationMs.coerceAtLeast(30_000L)
        _runtime.update { current ->
            current.copy(
                questCooldownUntilMs = current.questCooldownUntilMs + (questId to until),
                questCooldownReasons = current.questCooldownReasons + (questId to reason),
            )
        }
    }

    fun clearQuestCooldown(questId: String) {
        _runtime.update { current ->
            current.copy(
                questCooldownUntilMs = current.questCooldownUntilMs - questId,
                questCooldownReasons = current.questCooldownReasons - questId,
            )
        }
    }

    fun clearAllQuestCooldowns() {
        _runtime.update { current ->
            current.copy(
                questCooldownUntilMs = emptyMap(),
                questCooldownReasons = emptyMap(),
            )
        }
    }

    fun recordQuestCompletedInSession(title: String, gems: Int) {
        val label = if (gems > 0) "$title (+$gems Gem)" else title
        _runtime.update { current ->
            val next = (listOf(label) + current.completedQuestTitlesSession).distinct().take(20)
            current.copy(completedQuestTitlesSession = next)
        }
    }

    fun recordQuestActionTick(reset: Boolean = false) {
        _runtime.update { current ->
            current.copy(
                questActionsSinceLastCheck = if (reset) 0 else current.questActionsSinceLastCheck + 1,
            )
        }
    }

    fun hydrateStats(saved: SessionStats) {
        _runtime.update { current ->
            // Only hydrate if runtime hasn't already accumulated fresher live stats in this process
            val cur = current.stats
            val hasLive = cur.attacksCompleted > 0 || cur.builderBaseAttacks > 0 ||
                cur.buildingsBuilt > 0 || cur.buildingsUpgraded > 0 || cur.wallsUpgraded > 0 ||
                cur.lastHomeResources.gold > 0L || cur.lastBuilderStatus.isValid
            if (hasLive) current else current.copy(stats = saved)
        }
    }

    fun updateStats(transform: (SessionStats) -> SessionStats) {
        var latest: SessionStats? = null
        _runtime.update {
            val next = transform(it.stats)
            latest = next
            it.copy(stats = next)
        }
        latest?.let { runCatching { statsPersistListener?.invoke(it) } }
    }

    fun markSessionStarted() {
        updateStats { cur ->
            if (cur.startedAtMs <= 0L) cur.copy(startedAtMs = System.currentTimeMillis()) else cur
        }
    }

    fun resetStats() {
        val fresh = SessionStats(startedAtMs = System.currentTimeMillis())
        _runtime.update { it.copy(stats = fresh) }
        runCatching { statsPersistListener?.invoke(fresh) }
    }

    fun setAction(action: String, screenState: GameScreenState? = null) {
        _runtime.update { current ->
            current.copy(
                currentAction = action,
                screenState = screenState ?: current.screenState,
            )
        }
    }

    fun recordStopReason(reason: String, isError: Boolean = false) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val formatted = "[$time] $reason"
        _runtime.update { current ->
            current.copy(
                lastStopReason = formatted,
                lastStopIsError = isError,
                currentAction = reason,
            )
        }
    }

    fun clearStopReason() {
        _runtime.update { current ->
            current.copy(lastStopReason = "", lastStopIsError = false)
        }
    }

    fun log(message: String, level: LogLevel = LogLevel.INFO) {
        val entry = BotLogEntry(
            timestampMs = System.currentTimeMillis(),
            level = level,
            message = message,
        )
        _logs.update { current ->
            (listOf(entry) + current).take(MAX_LOGS)
        }
        runCatching { android.util.Log.i("CocAutoBot", "[${level.name}] $message") }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }
}
