package com.cocauto.helper

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Diamond
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cocauto.helper.bridge.ShizukuAdbBridge
import com.cocauto.helper.model.BotRunStatus
import com.cocauto.helper.model.BotStateStore
import com.cocauto.helper.model.ControlBackendMode
import com.cocauto.helper.model.LogLevel
import com.cocauto.helper.service.BotForegroundService
import com.cocauto.helper.service.CocAccessibilityService
import com.cocauto.helper.ui.MainViewModel
import com.cocauto.helper.ui.components.StatusPill
import com.cocauto.helper.ui.screens.CalibrationAndLogsTab
import com.cocauto.helper.ui.screens.DashboardTab
import com.cocauto.helper.ui.screens.FarmTab
import com.cocauto.helper.ui.screens.PermissionSummary
import com.cocauto.helper.ui.screens.QuestsTab
import com.cocauto.helper.ui.screens.UpgradeTab
import com.cocauto.helper.ui.theme.ClashCrimson
import com.cocauto.helper.ui.theme.ClashEmerald
import com.cocauto.helper.ui.theme.ClashGold
import com.cocauto.helper.ui.theme.CoCAutoTheme
import com.cocauto.helper.ui.theme.SlateSurface
import com.cocauto.helper.ui.theme.TextSecondary
import com.cocauto.helper.updater.UpdateReleaseInfo
import com.cocauto.helper.vision.ScreenStateDetector
import rikka.shizuku.Shizuku
import java.io.File

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private var pendingAutoStartAfterProjection = false
    private var notificationsGranted by mutableStateOf(true)
    private var batteryUnrestricted by mutableStateOf(false)
    private var overlayGranted by mutableStateOf(false)
    private var shizukuRunning by mutableStateOf(false)
    private var shizukuGranted by mutableStateOf(false)
    private var hasAutoRequestedShizuku = false

    private val shizukuBinderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread {
            refreshSystemPermissionFlags()
            val cfg = BotStateStore.config.value.bridge
            if (cfg.autoConnectOnLaunch &&
                (cfg.mode == ControlBackendMode.AUTO_ADB || cfg.mode == ControlBackendMode.SHIZUKU_ADB)
            ) {
                if (shizukuGranted) {
                    viewModel.autoConnectBridge(reason = "Shizuku sẵn sàng", forceReconnect = false)
                } else if (shizukuRunning && !BotStateStore.runtime.value.bridgeConnected && !hasAutoRequestedShizuku && cfg.mode == ControlBackendMode.SHIZUKU_ADB) {
                    hasAutoRequestedShizuku = true
                    viewModel.requestShizukuPermission()
                }
            }
        }
    }

    private val shizukuBinderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread {
            refreshSystemPermissionFlags()
            val cfg = BotStateStore.config.value.bridge
            if (cfg.mode == ControlBackendMode.AUTO_ADB) {
                // Seamlessly fail over to 127.0.0.1:5555 (works on 4G without Wi-Fi!) if Shizuku stops
                viewModel.autoConnectBridge(reason = "Shizuku ngắt — chuyển dự phòng ADB 4G", forceReconnect = true)
            } else if (cfg.mode == ControlBackendMode.SHIZUKU_ADB) {
                BotStateStore.updateRuntime {
                    it.copy(bridgeConnected = false, bridgeStatusText = "Shizuku binder đã ngắt kết nối")
                }
            }
        }
    }

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == ShizukuAdbBridge.SHIZUKU_PERM_REQ_CODE) {
            refreshSystemPermissionFlags()
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Đã cấp quyền Shizuku ADB!", Toast.LENGTH_SHORT).show()
                viewModel.autoConnectBridge(reason = "đã cấp quyền Shizuku", forceReconnect = true)
            } else {
                Toast.makeText(this, "Bạn đã từ chối quyền Shizuku.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val shouldAutoStart = pendingAutoStartAfterProjection
            pendingAutoStartAfterProjection = false
            BotForegroundService.startWithProjection(
                context = this,
                resultCode = result.resultCode,
                data = data,
                autoStartBot = shouldAutoStart,
            )
            if (shouldAutoStart) {
                launchClashOfClansIfInstalled()
            }
        } else {
            pendingAutoStartAfterProjection = false
            BotStateStore.log("Người dùng đã từ chối quyền chụp màn hình.", LogLevel.WARN)
            Toast.makeText(this, "Cần cấp quyền chụp màn hình ở chế độ Trợ năng cũ!", Toast.LENGTH_SHORT).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationsGranted = granted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceivedListener)
            Shizuku.addBinderDeadListener(shizukuBinderDeadListener)
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        }
        refreshSystemPermissionFlags()

        setContent {
            CoCAutoTheme {
                CoCAutoAppShell()
            }
        }
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        runCatching {
            Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener)
            Shizuku.removeBinderDeadListener(shizukuBinderDeadListener)
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshSystemPermissionFlags()
        val cfg = BotStateStore.config.value.bridge
        if (cfg.autoConnectOnLaunch && cfg.mode != ControlBackendMode.ACCESSIBILITY_LEGACY) {
            viewModel.autoConnectBridge(
                reason = "mở app",
                forceReconnect = !BotStateStore.runtime.value.bridgeConnected,
            )
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_REQUEST_PROJECTION_AND_START, false) == true) {
            intent.removeExtra(EXTRA_REQUEST_PROJECTION_AND_START)
            if (!BotStateStore.runtime.value.mediaProjectionReady) {
                requestMediaProjection(autoStart = true)
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun CoCAutoAppShell() {
        val runtime by viewModel.runtime.collectAsStateWithLifecycle()
        val config by viewModel.config.collectAsStateWithLifecycle()
        val calibration by viewModel.calibration.collectAsStateWithLifecycle()
        val logs by viewModel.logs.collectAsStateWithLifecycle()
        val updateState by viewModel.updateState.collectAsStateWithLifecycle()

        var selectedTab by rememberSaveable { mutableIntStateOf(0) }

        val accessibilityReady = runtime.accessibilityConnected || isAccessibilityServiceEnabled()
        val captureReady = runtime.mediaProjectionReady ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && runtime.accessibilityConnected)
        val bridgeReady = when (config.bridge.mode) {
            ControlBackendMode.AUTO_ADB -> runtime.bridgeConnected || (shizukuRunning && shizukuGranted)
            ControlBackendMode.SHIZUKU_ADB -> runtime.bridgeConnected || (shizukuRunning && shizukuGranted)
            ControlBackendMode.LOCAL_ADB_TCP, ControlBackendMode.PC_HTTP_ADB -> runtime.bridgeConnected
            ControlBackendMode.ACCESSIBILITY_LEGACY -> accessibilityReady && captureReady
        }

        val permSummary = PermissionSummary(
            bridgeReady = bridgeReady,
            overlayGranted = overlayGranted,
            accessibilityEnabled = accessibilityReady,
            mediaProjectionReady = captureReady,
            notificationsGranted = notificationsGranted,
            batteryUnrestricted = batteryUnrestricted,
            shizukuRunning = shizukuRunning,
            shizukuGranted = shizukuGranted,
        )

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_app_logo),
                                contentDescription = "CoC Auto",
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(1.dp, ClashGold.copy(alpha = 0.65f), RoundedCornerShape(10.dp)),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "CoC Auto",
                                    fontWeight = FontWeight.Bold,
                                    color = ClashGold,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = "v${BuildConfig.VERSION_NAME} • ADB Bridge",
                                    color = TextSecondary,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    },
                    actions = {
                        val netLabel = runtime.networkTypeLabel.ifBlank { "ADB" }
                        StatusPill(
                            text = if (bridgeReady) "ADB • $netLabel" else "Chưa nối ADB",
                            color = if (bridgeReady) ClashEmerald else ClashCrimson,
                            showDot = true,
                            modifier = Modifier.padding(end = 12.dp),
                        )
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = SlateSurface),
                )
            },
            bottomBar = {
                NavigationBar(containerColor = SlateSurface) {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Default.Dashboard, contentDescription = null) },
                        label = { Text("Tổng quan") },
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Default.Diamond, contentDescription = null) },
                        label = { Text("Nhiệm vụ") },
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Default.SportsEsports, contentDescription = null) },
                        label = { Text("Farm") },
                    )
                    NavigationBarItem(
                        selected = selectedTab == 3,
                        onClick = { selectedTab = 3 },
                        icon = { Icon(Icons.Default.Build, contentDescription = null) },
                        label = { Text("Nâng cấp") },
                    )
                    NavigationBarItem(
                        selected = selectedTab == 4,
                        onClick = { selectedTab = 4 },
                        icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                        label = { Text("Hệ thống") },
                    )
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                when (selectedTab) {
                    0 -> DashboardTab(
                        runtime = runtime,
                        config = config,
                        permissions = permSummary,
                        updateState = updateState,
                        onUpdateConfig = { viewModel.updateConfig(it) },
                        onApplyQuickPreset = { preset ->
                            viewModel.applyQuickPreset(preset)
                            Toast.makeText(this@MainActivity, "Đã chọn: ${preset.shortLabel}", Toast.LENGTH_SHORT).show()
                        },
                        onRunModeChange = { mode ->
                            viewModel.updateConfig { it.copy(runMode = mode) }
                        },
                        onStartOrToggle = { handleStartOrToggle(permSummary) },
                        onStop = { BotForegroundService.stopBot(this@MainActivity, "Bạn đã bấm nút Dừng trong ứng dụng") },
                        onToggleFloatingIcon = { toggleFloatingIconOverlay() },
                        onToggleBlackScreen = { toggleBlackScreenOverGame() },
                        onOpenCalibrationInGame = { openCalibrationOverGame() },
                        onTestBridge = {
                            viewModel.testActiveBridge { res ->
                                runOnUiThread {
                                    val msg = res.fold(
                                        onSuccess = { it },
                                        onFailure = { it.message ?: "Chưa kết nối được ADB cầu nối" },
                                    )
                                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                        onBridgeModeChanged = { newMode ->
                            viewModel.updateConfig { it.copy(bridge = it.bridge.copy(mode = newMode)) }
                            if (newMode != ControlBackendMode.ACCESSIBILITY_LEGACY) {
                                viewModel.autoConnectBridge(reason = "đổi chế độ ${newMode.label}", forceReconnect = true)
                            }
                        },
                        onRequestShizuku = { viewModel.requestShizukuPermission() },
                        onOpenShizukuApp = { openShizukuAppOrStore() },
                        onRequestOverlayPermission = { openOverlayPermissionSettings() },
                        onRequestAccessibility = { openAccessibilitySettings() },
                        onRequestMediaProjection = { requestMediaProjection(autoStart = false) },
                        onRequestNotifications = { requestNotificationPermission() },
                        onRequestBatteryExemption = { requestIgnoreBatteryOptimizations() },
                        onDownloadUpdate = { release -> handleDownloadAndInstall(release) },
                        onInstallUpdate = { file -> handleInstallApk(file) },
                        onResetStats = { viewModel.resetSessionStats() },
                        onOpenQuestsTab = { selectedTab = 1 },
                    )

                    1 -> QuestsTab(
                        config = config,
                        runtime = runtime,
                        onUpdateConfig = { viewModel.updateConfig(it) },
                        onStartQuestHunterMode = {
                            val isAlreadyRunningQuest = (runtime.status == BotRunStatus.RUNNING || runtime.status == BotRunStatus.WAITING_GAME) &&
                                config.runMode == com.cocauto.helper.model.BotRunMode.QUEST_HUNTER
                            if (isAlreadyRunningQuest) {
                                handleStartOrToggle(permSummary)
                            } else {
                                viewModel.updateConfig {
                                    it.copy(
                                        runMode = com.cocauto.helper.model.BotRunMode.QUEST_HUNTER,
                                        questGem = it.questGem.copy(enabled = true, autoDetectQuests = true, sequentialMode = true),
                                    )
                                }
                                if (runtime.status == BotRunStatus.STOPPED || runtime.status == BotRunStatus.PAUSED) {
                                    handleStartOrToggle(permSummary)
                                } else {
                                    Toast.makeText(this@MainActivity, "Đã chuyển sang chế độ Cày Nhiệm vụ từng mục 1!", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        onScanGemQuestsNow = {
                            BotForegroundService.runGemQuestScanNow(this@MainActivity) { summary ->
                                runOnUiThread {
                                    Toast.makeText(this@MainActivity, summary, Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                        onPinQuest = { questId -> viewModel.pinQuest(questId) },
                        onMoveQuestUp = { questId -> viewModel.moveQuestInQueue(questId, moveUp = true) },
                        onMoveQuestDown = { questId -> viewModel.moveQuestInQueue(questId, moveUp = false) },
                        onResetQuestOrder = { viewModel.resetCustomQuestOrder() },
                        onToggleQuestEnabled = { questId -> viewModel.toggleQuestEnabled(questId) },
                        onClearQuestCooldown = { questId -> viewModel.clearQuestCooldown(questId) },
                        onClearDetectedQuests = { viewModel.clearDetectedQuests() },
                    )

                    2 -> FarmTab(
                        config = config,
                        runtime = runtime,
                        onUpdateConfig = { viewModel.updateConfig(it) },
                        onOpenQuestsTab = { selectedTab = 1 },
                    )

                    3 -> UpgradeTab(
                        config = config,
                        builderStatus = runtime.stats.lastBuilderStatus,
                        onUpdateConfig = { viewModel.updateConfig(it) },
                    )

                    4 -> CalibrationAndLogsTab(
                        runtime = runtime,
                        config = config,
                        calibration = calibration,
                        logs = logs,
                        currentVersionLabel = viewModel.currentVersionLabel,
                        updateState = updateState,
                        onUpdateConfig = { viewModel.updateConfig(it) },
                        onCheckUpdatesNow = { viewModel.checkForUpdatesNow() },
                        onDownloadUpdate = { release -> handleDownloadAndInstall(release) },
                        onInstallUpdate = { file -> handleInstallApk(file) },
                        onSelectPreset = { viewModel.applyAspectPreset(it) },
                        onOpenCalibrationOverlay = { openCalibrationOverGame() },
                        onRunOcrTestNow = {
                            BotForegroundService.runLiveOcrTest(this@MainActivity, calibration) { summary ->
                                runOnUiThread {
                                    Toast.makeText(this@MainActivity, summary, Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                        onExportJson = { viewModel.exportJson() },
                        onImportJson = { viewModel.importJson(it) },
                        onClearLogs = { viewModel.clearLogs() },
                    )
                }
            }
        }
    }

    private fun handleStartOrToggle(perms: PermissionSummary) {
        val mode = BotStateStore.config.value.bridge.mode
        val runtime = BotStateStore.runtime.value

        if (runtime.status == BotRunStatus.RUNNING ||
            runtime.status == BotRunStatus.WAITING_GAME ||
            runtime.status == BotRunStatus.PAUSED
        ) {
            BotForegroundService.toggleRunOrPause(this)
            return
        }

        if (mode != ControlBackendMode.ACCESSIBILITY_LEGACY) {
            if (mode == ControlBackendMode.SHIZUKU_ADB) {
                if (!perms.shizukuRunning) {
                    Toast.makeText(this, "Hãy mở app Shizuku và khởi động qua Gỡ lỗi không dây trước!", Toast.LENGTH_LONG).show()
                    openShizukuAppOrStore()
                    return
                }
                if (!perms.shizukuGranted) {
                    viewModel.requestShizukuPermission()
                    return
                }
            } else if (mode == ControlBackendMode.AUTO_ADB && !perms.bridgeReady && perms.shizukuRunning && !perms.shizukuGranted) {
                viewModel.requestShizukuPermission()
                return
            }
            if (!perms.overlayGranted) {
                Toast.makeText(this, "Khuyên bật 'Hiển thị trên ứng dụng khác' để hiện icon nổi!", Toast.LENGTH_SHORT).show()
            }
            BotForegroundService.startAdbBridge(this, autoStartBot = true, showHud = perms.overlayGranted)
            launchClashOfClansIfInstalled()
            return
        }

        // Legacy Accessibility mode
        if (!perms.accessibilityEnabled) {
            Toast.makeText(this, "Hãy bật Dịch vụ Trợ năng (CoC Auto) trước!", Toast.LENGTH_LONG).show()
            openAccessibilitySettings()
            return
        }
        val canUseAccessibilityScreenshot = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && runtime.accessibilityConnected
        if (!runtime.mediaProjectionReady && !canUseAccessibilityScreenshot) {
            requestMediaProjection(autoStart = true)
            return
        }
        if (!runtime.mediaProjectionReady && canUseAccessibilityScreenshot) {
            BotForegroundService.startWithAccessibilityCapture(this, autoStartBot = true)
            launchClashOfClansIfInstalled()
            return
        }
        BotForegroundService.toggleRunOrPause(this)
        launchClashOfClansIfInstalled()
    }

    private fun handleDownloadAndInstall(release: UpdateReleaseInfo) {
        viewModel.downloadUpdate(release) { apkFile ->
            runOnUiThread {
                handleInstallApk(apkFile)
            }
        }
    }

    private fun handleInstallApk(apkFile: File) {
        if (!viewModel.canInstallPackages()) {
            Toast.makeText(
                this,
                "Hãy bật quyền 'Cho phép cài đặt từ nguồn này' cho CoC Auto rồi bấm Cài đặt lại!",
                Toast.LENGTH_LONG,
            ).show()
            runCatching { startActivity(viewModel.buildInstallPermissionIntent()) }
            return
        }
        viewModel.installApk(this, apkFile)
    }

    private fun toggleFloatingIconOverlay() {
        if (Settings.canDrawOverlays(this)) {
            BotForegroundService.toggleFloatingHud(this)
            return
        }
        val acc = CocAccessibilityService.instance
        if (acc != null) {
            acc.toggleFloatingHud()
            return
        }
        Toast.makeText(this, "Hãy cấp quyền 'Hiển thị trên ứng dụng khác' để hiện icon nổi!", Toast.LENGTH_LONG).show()
        openOverlayPermissionSettings()
    }

    private fun toggleBlackScreenOverGame() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Hãy cấp quyền 'Hiển thị trên ứng dụng khác' để dùng chế độ Màn hình đen!", Toast.LENGTH_LONG).show()
            openOverlayPermissionSettings()
            return
        }
        val turningOn = !BotStateStore.runtime.value.blackScreenActive
        if (turningOn) {
            launchClashOfClansIfInstalled()
        }
        BotForegroundService.setBlackScreen(this, turningOn)
    }

    private fun openCalibrationOverGame() {
        if (Settings.canDrawOverlays(this)) {
            launchClashOfClansIfInstalled()
            BotForegroundService.startAdbBridge(
                context = this,
                autoStartBot = false,
                showHud = true,
                openCalibration = true,
            )
            return
        }
        val acc = CocAccessibilityService.instance
        if (acc != null) {
            launchClashOfClansIfInstalled()
            acc.showFloatingHud(startExpanded = false)
            acc.showCalibrationOverlay(autoDetectImmediately = true)
            return
        }
        Toast.makeText(this, "Hãy cấp quyền 'Hiển thị trên ứng dụng khác' trước!", Toast.LENGTH_LONG).show()
        openOverlayPermissionSettings()
    }

    private fun openShizukuAppOrStore() {
        val launch = packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
        if (launch != null) {
            runCatching { startActivity(launch) }
        } else {
            Toast.makeText(this, "Chưa cài app Shizuku — mở trang tải Shizuku...", Toast.LENGTH_LONG).show()
            val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/"))
            runCatching { startActivity(web) }
        }
    }

    private fun openOverlayPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        runCatching { startActivity(intent) }
    }

    private fun requestMediaProjection(autoStart: Boolean) {
        pendingAutoStartAfterProjection = autoStart
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mgr.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mgr.createScreenCaptureIntent()
        }
        mediaProjectionLauncher.launch(captureIntent)
    }

    private fun openAccessibilitySettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            notificationsGranted = true
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        runCatching { startActivity(intent) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    private fun launchClashOfClansIfInstalled() {
        val intent = packageManager.getLaunchIntentForPackage(ScreenStateDetector.COC_PACKAGE)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        if (intent != null) {
            runCatching { startActivity(intent) }
        } else {
            Toast.makeText(this, "Chưa thấy Clash of Clans cài trên máy — hãy mở game thủ công.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshSystemPermissionFlags() {
        overlayGranted = Settings.canDrawOverlays(this)
        shizukuRunning = viewModel.isShizukuRunning()
        shizukuGranted = viewModel.hasShizukuPermission()
        notificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        batteryUnrestricted = pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        return enabled.contains("$packageName/${CocAccessibilityService::class.java.name}") ||
            enabled.contains("$packageName/.service.CocAccessibilityService")
    }

    companion object {
        const val EXTRA_REQUEST_PROJECTION_AND_START = "extra_request_projection_and_start"
        private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    }
}
