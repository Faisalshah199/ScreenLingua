package com.screenlingua.app.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.screenlingua.app.ui.components.AppExclusionSheet
import com.screenlingua.app.ui.components.AppUpdateSection
import com.screenlingua.app.ui.components.BehaviorAndPrivacySection
import com.screenlingua.app.ui.components.BubbleAppearanceSection
import com.screenlingua.app.ui.components.LanguageModelSection
import com.screenlingua.app.ui.components.LanguagePickerSheet
import com.screenlingua.app.ui.components.MasterControlCard
import com.screenlingua.app.ui.components.PermissionSetupSection
import com.screenlingua.app.ui.components.UpdateAvailableBanner
import com.screenlingua.app.util.PermissionHelper

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScreenLinguaSettingsScreen(
    viewModel: MainViewModel
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    var showLanguageSheet by remember { mutableStateOf(false) }
    var showExclusionSheet by remember { mutableStateOf(false) }
    var showAutoTranslateAppsSheet by remember { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        if (!granted) {
            runCatching {
                context.startActivity(PermissionHelper.createNotificationSettingsIntent(context))
            }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshPermissions()
        viewModel.refreshModels()
    }

    LaunchedEffect(viewModel) {
        viewModel.snackbarMessages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    val selectedLanguage = remember(uiState.languages, uiState.settings.targetLanguageCode) {
        uiState.languages.firstOrNull { it.code == uiState.settings.targetLanguageCode }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "ScreenLingua",
                        fontWeight = FontWeight.Bold
                    )
                },
                scrollBehavior = scrollBehavior
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            item(key = "master_control") {
                MasterControlCard(
                    serviceEnabled = uiState.settings.floatingServiceEnabled,
                    controlStyle = uiState.settings.controlStyle,
                    runtimeStatus = uiState.runtime,
                    targetLanguageCode = uiState.settings.targetLanguageCode,
                    onToggleService = viewModel::setFloatingServiceEnabled
                )
            }

            item(key = "update_banner") {
                UpdateAvailableBanner(
                    state = uiState.updateState,
                    onStartUpdate = viewModel::downloadAndInstallUpdate,
                    onInstallReady = viewModel::installDownloadedUpdate
                )
            }

            item(key = "permissions") {
                PermissionSetupSection(
                    permissions = uiState.permissions,
                    onOpenOverlaySettings = {
                        runCatching {
                            context.startActivity(PermissionHelper.createOverlaySettingsIntent(context))
                        }
                    },
                    onOpenAccessibilitySettings = {
                        runCatching {
                            context.startActivity(PermissionHelper.createAccessibilitySettingsIntent())
                        }
                    },
                    onOpenAppInfoSettings = {
                        runCatching {
                            context.startActivity(PermissionHelper.createAppInfoSettingsIntent(context))
                        }
                    },
                    onRequestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            !uiState.permissions.notificationsGranted
                        ) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            runCatching {
                                context.startActivity(
                                    PermissionHelper.createNotificationSettingsIntent(context)
                                )
                            }
                        }
                    }
                )
            }

            item(key = "language_models") {
                LanguageModelSection(
                    selectedLanguage = selectedLanguage,
                    downloadedCount = uiState.downloadedCount,
                    wifiOnlyDownloads = uiState.settings.wifiOnlyModelDownloads,
                    onOpenLanguagePicker = { showLanguageSheet = true },
                    onDownloadSelected = viewModel::downloadLanguageModel,
                    onToggleWifiOnly = viewModel::setWifiOnlyModelDownloads
                )
            }

            item(key = "bubble_controls") {
                BubbleAppearanceSection(
                    controlStyle = uiState.settings.controlStyle,
                    opacity = uiState.settings.bubbleOpacity,
                    bubbleSize = uiState.settings.bubbleSize,
                    autoHideOnKeyboard = uiState.settings.autoHideOnKeyboard,
                    onControlStyleChange = viewModel::setControlStyle,
                    onOpacityChange = viewModel::setBubbleOpacity,
                    onBubbleSizeChange = viewModel::setBubbleSize,
                    onAutoHideKeyboardChange = viewModel::setAutoHideOnKeyboard
                )
            }

            item(key = "behavior_privacy") {
                BehaviorAndPrivacySection(
                    liveScrollTranslation = uiState.settings.liveScrollTranslation,
                    captureEngineMode = uiState.settings.captureEngineMode,
                    bilingualMode = uiState.settings.bilingualMode,
                    skipNavigationChrome = uiState.settings.skipNavigationChrome,
                    autoTranslateAppCount = uiState.settings.autoTranslatePackages.size,
                    ocrFallbackEnabled = uiState.settings.ocrFallbackEnabled,
                    isMediaProjectionReady = uiState.runtime.isMediaProjectionReady,
                    ocrScript = uiState.settings.ocrScript,
                    excludedAppCount = uiState.settings.excludedPackages.size,
                    cacheEntryCount = uiState.cacheEntryCount,
                    onToggleLiveScroll = viewModel::setLiveScrollTranslation,
                    onSelectCaptureEngineMode = viewModel::setCaptureEngineMode,
                    onToggleBilingualMode = viewModel::setBilingualMode,
                    onToggleSkipNavChrome = viewModel::setSkipNavigationChrome,
                    onOpenAutoTranslateApps = {
                        viewModel.loadInstalledAppsIfNeeded()
                        showAutoTranslateAppsSheet = true
                    },
                    onToggleOcrFallback = viewModel::setOcrFallbackEnabled,
                    onRequestMediaProjection = viewModel::requestMediaProjectionConsent,
                    onSelectOcrScript = viewModel::setOcrScript,
                    onOpenExclusionList = {
                        viewModel.loadInstalledAppsIfNeeded()
                        showExclusionSheet = true
                    },
                    onClearCache = viewModel::clearTranslationCache
                )
            }

            item(key = "app_updates") {
                AppUpdateSection(
                    updateState = uiState.updateState,
                    onCheckForUpdates = { viewModel.checkForUpdates(silent = false) },
                    onDownloadAndInstall = viewModel::downloadAndInstallUpdate,
                    onInstallDownloaded = viewModel::installDownloadedUpdate
                )
            }

            item(key = "footer_tip") {
                Text(
                    text = "Tip: Tap the slim Side Bar edge handle to start/stop Live Translation, or swipe it inward to slide out quick controls (Smart Auto vs Comics/OCR, languages, Bilingual Compare, Always-Translate App, Copy, and Read Aloud). You can also add ScreenLingua to Android's Quick Settings shade.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (showLanguageSheet) {
        LanguagePickerSheet(
            languages = uiState.languages,
            selectedCode = uiState.settings.targetLanguageCode,
            onSelectLanguage = { code ->
                viewModel.selectTargetLanguage(code)
                showLanguageSheet = false
            },
            onDownloadModel = viewModel::downloadLanguageModel,
            onDeleteModel = viewModel::deleteLanguageModel,
            onDismiss = { showLanguageSheet = false }
        )
    }

    if (showAutoTranslateAppsSheet) {
        AppExclusionSheet(
            title = "Always-Translate Apps",
            description = "ScreenLingua automatically activates Live Translation whenever you open any selected app (just like Chrome's Always Translate feature).",
            selectedFilterLabel = "Auto",
            installedApps = uiState.installedApps,
            excludedPackages = uiState.settings.autoTranslatePackages,
            isLoading = uiState.isLoadingApps,
            onTogglePackage = viewModel::toggleAutoTranslatePackage,
            onClearAll = viewModel::clearAllAutoTranslatePackages,
            onDismiss = { showAutoTranslateAppsSheet = false }
        )
    }

    if (showExclusionSheet) {
        AppExclusionSheet(
            title = "Excluded Apps",
            description = "ScreenLingua automatically hides its floating bubble and pauses scanning inside selected apps (such as banking or password managers).",
            selectedFilterLabel = "Excluded",
            installedApps = uiState.installedApps,
            excludedPackages = uiState.settings.excludedPackages,
            isLoading = uiState.isLoadingApps,
            onTogglePackage = viewModel::toggleExcludedPackage,
            onClearAll = viewModel::clearAllExcludedPackages,
            onDismiss = { showExclusionSheet = false }
        )
    }
}
