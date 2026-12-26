package com.screenlingua.app.ui

import android.app.Application
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.screenlingua.app.ScreenLinguaApp
import com.screenlingua.app.accessibility.AccessibilityBridge
import com.screenlingua.app.capture.ScreenCapturePermissionActivity
import com.screenlingua.app.data.model.BubbleSize
import com.screenlingua.app.data.model.CaptureEngineMode
import com.screenlingua.app.data.model.ControlStyle
import com.screenlingua.app.data.model.InstalledAppInfo
import com.screenlingua.app.data.model.LanguageOption
import com.screenlingua.app.data.model.OcrScript
import com.screenlingua.app.data.model.SupportedLanguages
import com.screenlingua.app.data.model.UserSettings
import com.screenlingua.app.service.FloatingTranslatorService
import com.screenlingua.app.service.ServiceRuntimeState
import com.screenlingua.app.service.TranslatorRuntimeStatus
import com.screenlingua.app.ui.components.AppUpdateUiState
import com.screenlingua.app.update.AppUpdater
import com.screenlingua.app.update.DownloadProgress
import com.screenlingua.app.update.ReleaseInfo
import com.screenlingua.app.update.UpdateCheckResult
import com.screenlingua.app.update.UpdateDownloadResult
import com.screenlingua.app.util.InstalledAppsProvider
import com.screenlingua.app.util.PermissionHelper
import com.screenlingua.app.util.PermissionStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class MainUiState(
    val settings: UserSettings = UserSettings(),
    val permissions: PermissionStatus = PermissionStatus(),
    val runtime: TranslatorRuntimeStatus = TranslatorRuntimeStatus(),
    val languages: List<LanguageOption> = SupportedLanguages.all,
    val downloadedCount: Int = 0,
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val isLoadingApps: Boolean = false,
    val cacheEntryCount: Int = 0,
    val updateState: AppUpdateUiState = AppUpdateUiState.Idle
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as ScreenLinguaApp
    private val settingsRepo = app.settingsRepository
    private val modelManager = app.modelManager
    private val appUpdater = AppUpdater(application)

    private val _permissions = MutableStateFlow(PermissionHelper.checkStatus(application))
    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    private val _isLoadingApps = MutableStateFlow(false)
    private val _cacheEntryCount = MutableStateFlow(app.translationCache.size())
    private val _updateState = MutableStateFlow<AppUpdateUiState>(AppUpdateUiState.Idle)
    private var updateJob: Job? = null
    private var waitingForInstallPermission: Boolean = false

    private val _snackbarMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarMessages: SharedFlow<String> = _snackbarMessages.asSharedFlow()

    private val languageOptionsFlow = combine(
        modelManager.downloadedLanguages,
        modelManager.downloadingLanguages
    ) { downloaded, downloading ->
        SupportedLanguages.all.map { lang ->
            lang.copy(
                isDownloaded = lang.code in downloaded,
                isDownloading = lang.code in downloading
            )
        }
    }

    val uiState: StateFlow<MainUiState> = combine(
        combine(
            settingsRepo.settingsFlow,
            _permissions,
            ServiceRuntimeState.status,
            AccessibilityBridge.isConnected
        ) { settings, perms, runtime, accConnected ->
            val syncedPerms = perms.copy(
                accessibilityRunning = accConnected,
                accessibilityEnabledInSettings = perms.accessibilityEnabledInSettings || accConnected
            )
            Triple(settings, syncedPerms, runtime)
        },
        combine(
            languageOptionsFlow,
            _installedApps,
            _isLoadingApps,
            _cacheEntryCount,
            _updateState
        ) { langs, apps, loadingApps, cacheCount, updateState ->
            Quint(langs, apps, loadingApps, cacheCount, updateState)
        }
    ) { (settings, perms, runtime), (langs, apps, loadingApps, cacheCount, updateState) ->
        MainUiState(
            settings = settings,
            permissions = perms,
            runtime = runtime,
            languages = langs,
            downloadedCount = langs.count { it.isDownloaded },
            installedApps = apps,
            isLoadingApps = loadingApps,
            cacheEntryCount = cacheCount,
            updateState = updateState
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = MainUiState(permissions = _permissions.value)
    )

    init {
        refreshModels()
        refreshPermissions()
        checkForUpdates(silent = true)
    }

    fun refreshPermissions() {
        _permissions.value = PermissionHelper.checkStatus(app)
        _cacheEntryCount.value = app.translationCache.size()
        resumePendingInstallIfPermitted()
    }

    fun checkForUpdates(silent: Boolean = false) {
        if (_updateState.value is AppUpdateUiState.Downloading) return
        updateJob?.cancel()
        updateJob = viewModelScope.launch {
            if (!silent) {
                _updateState.value = AppUpdateUiState.Checking
            }
            when (val result = appUpdater.checkForUpdate()) {
                is UpdateCheckResult.UpdateAvailable -> {
                    _updateState.value = AppUpdateUiState.Available(result.release)
                    if (!silent) {
                        _snackbarMessages.tryEmit("Update v${result.release.versionName} available.")
                    }
                }

                is UpdateCheckResult.UpToDate -> {
                    _updateState.value = AppUpdateUiState.UpToDate(result.currentVersion)
                    if (!silent) {
                        _snackbarMessages.tryEmit("ScreenLingua v${result.currentVersion} is up to date.")
                    }
                }

                is UpdateCheckResult.Error -> {
                    if (!silent) {
                        _updateState.value = AppUpdateUiState.Error(result.message)
                        _snackbarMessages.tryEmit(result.message)
                    }
                }
            }
        }
    }

    fun downloadAndInstallUpdate(release: ReleaseInfo) {
        if (_updateState.value is AppUpdateUiState.Downloading) return
        updateJob?.cancel()
        updateJob = viewModelScope.launch {
            _updateState.value = AppUpdateUiState.Downloading(
                release = release,
                progress = DownloadProgress(0L, release.apkSizeBytes)
            )
            when (val download = appUpdater.downloadAndVerifyApk(release) { progress ->
                _updateState.value = AppUpdateUiState.Downloading(release, progress)
            }) {
                is UpdateDownloadResult.Ready -> {
                    val canInstall = appUpdater.canRequestPackageInstalls()
                    _updateState.value = AppUpdateUiState.ReadyToInstall(
                        release = release,
                        apkFile = download.apkFile,
                        needsInstallPermission = !canInstall
                    )
                    if (canInstall) {
                        val launched = appUpdater.launchInAppInstall(download.apkFile)
                        if (!launched) {
                            _snackbarMessages.tryEmit("Could not open Android package installer.")
                        }
                    } else {
                        waitingForInstallPermission = true
                        _snackbarMessages.tryEmit("Enable \"Allow from this source\" to install the update.")
                        runCatching { app.startActivity(appUpdater.createInstallUnknownAppsIntent()) }
                    }
                }

                is UpdateDownloadResult.Error -> {
                    _updateState.value = AppUpdateUiState.Error(download.message)
                    _snackbarMessages.tryEmit(download.message)
                }
            }
        }
    }

    fun installDownloadedUpdate() {
        val current = _updateState.value as? AppUpdateUiState.ReadyToInstall ?: return
        if (!appUpdater.canRequestPackageInstalls()) {
            waitingForInstallPermission = true
            _snackbarMessages.tryEmit("Enable \"Allow from this source\" to install the update.")
            runCatching { app.startActivity(appUpdater.createInstallUnknownAppsIntent()) }
            return
        }
        waitingForInstallPermission = false
        _updateState.value = current.copy(needsInstallPermission = false)
        val launched = appUpdater.launchInAppInstall(current.apkFile)
        if (!launched) {
            _snackbarMessages.tryEmit("Could not launch installer. Tap Install again.")
        }
    }

    private fun resumePendingInstallIfPermitted() {
        val current = _updateState.value as? AppUpdateUiState.ReadyToInstall ?: return
        if (appUpdater.canRequestPackageInstalls()) {
            _updateState.value = current.copy(needsInstallPermission = false)
            if (waitingForInstallPermission) {
                waitingForInstallPermission = false
                appUpdater.launchInAppInstall(current.apkFile)
            }
        }
    }

    fun refreshModels() {
        viewModelScope.launch {
            modelManager.refreshDownloadedModels()
        }
    }

    fun loadInstalledAppsIfNeeded() {
        if (_installedApps.value.isNotEmpty() || _isLoadingApps.value) return
        viewModelScope.launch {
            _isLoadingApps.value = true
            _installedApps.value = InstalledAppsProvider.loadLaunchableApps(app)
            _isLoadingApps.value = false
        }
    }

    fun setFloatingServiceEnabled(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled) {
                refreshPermissions()
                val perms = _permissions.value
                if (!perms.overlayGranted) {
                    _snackbarMessages.tryEmit("Grant \"Display over other apps\" permission first.")
                    settingsRepo.setFloatingServiceEnabled(false)
                    return@launch
                }
                settingsRepo.setFloatingServiceEnabled(true)
                ContextCompat.startForegroundService(
                    app,
                    FloatingTranslatorService.createStartIntent(app)
                )
                if (!perms.accessibilityRunning) {
                    val msg = if (perms.accessibilityNeedsRestart) {
                        "Side Bar started. Toggle Accessibility off & on once for 100% opaque live translation."
                    } else {
                        "Side Bar started. Enable Accessibility Service for 100% opaque live translation."
                    }
                    _snackbarMessages.tryEmit(msg)
                }
            } else {
                settingsRepo.setFloatingServiceEnabled(false)
                app.stopService(FloatingTranslatorService.createStopIntent(app))
            }
        }
    }

    fun selectTargetLanguage(code: String) {
        viewModelScope.launch {
            settingsRepo.setTargetLanguageCode(code)
            val isDownloaded = modelManager.isModelDownloaded(code)
            if (!isDownloaded) {
                val requireWifi = uiState.value.settings.wifiOnlyModelDownloads
                val name = SupportedLanguages.displayNameFor(code)
                _snackbarMessages.tryEmit("Downloading $name offline model…")
                val result = modelManager.downloadModel(code, requireWifi)
                if (result.isSuccess) {
                    _snackbarMessages.tryEmit("$name offline model ready.")
                } else {
                    _snackbarMessages.tryEmit("Failed to download $name model. Check network settings.")
                }
            }
        }
    }

    fun downloadLanguageModel(code: String) {
        viewModelScope.launch {
            val requireWifi = uiState.value.settings.wifiOnlyModelDownloads
            val name = SupportedLanguages.displayNameFor(code)
            val result = modelManager.downloadModel(code, requireWifi)
            if (result.isSuccess) {
                _snackbarMessages.tryEmit("Downloaded $name offline model.")
            } else {
                _snackbarMessages.tryEmit("Could not download $name model.")
            }
        }
    }

    fun deleteLanguageModel(code: String) {
        viewModelScope.launch {
            val name = SupportedLanguages.displayNameFor(code)
            val result = modelManager.deleteModel(code)
            if (result.isSuccess) {
                _snackbarMessages.tryEmit("Removed $name offline model.")
            } else {
                _snackbarMessages.tryEmit("Could not delete $name model.")
            }
        }
    }

    fun setControlStyle(style: ControlStyle) {
        viewModelScope.launch { settingsRepo.setControlStyle(style) }
    }

    fun setCaptureEngineMode(mode: CaptureEngineMode) {
        viewModelScope.launch { settingsRepo.setCaptureEngineMode(mode) }
    }

    fun setBubbleOpacity(opacity: Float) {
        viewModelScope.launch { settingsRepo.setBubbleOpacity(opacity) }
    }

    fun setBubbleSize(size: BubbleSize) {
        viewModelScope.launch { settingsRepo.setBubbleSize(size) }
    }

    fun setAutoHideOnKeyboard(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAutoHideOnKeyboard(enabled) }
    }

    fun setLiveScrollTranslation(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setLiveScrollTranslation(enabled) }
    }

    fun setBilingualMode(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setBilingualMode(enabled) }
    }

    fun setSkipNavigationChrome(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setSkipNavigationChrome(enabled) }
    }

    fun setOcrFallbackEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setOcrFallbackEnabled(enabled)
            if (enabled && ServiceRuntimeState.status.value.isServiceRunning &&
                !ServiceRuntimeState.status.value.isMediaProjectionReady
            ) {
                requestMediaProjectionConsent()
            }
        }
    }

    fun requestMediaProjectionConsent() {
        val perms = PermissionHelper.checkStatus(app)
        if (!perms.overlayGranted) {
            _snackbarMessages.tryEmit("Grant overlay permission before enabling OCR capture.")
            return
        }
        if (!ServiceRuntimeState.status.value.isServiceRunning) {
            ContextCompat.startForegroundService(
                app,
                FloatingTranslatorService.createStartIntent(app)
            )
            viewModelScope.launch { settingsRepo.setFloatingServiceEnabled(true) }
        }
        app.startActivity(
            ScreenCapturePermissionActivity.createIntent(app, scanImmediately = false)
        )
    }

    fun setOcrScript(script: OcrScript) {
        viewModelScope.launch { settingsRepo.setOcrScript(script) }
    }

    fun setWifiOnlyModelDownloads(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setWifiOnlyModelDownloads(enabled) }
    }

    fun toggleExcludedPackage(packageName: String) {
        viewModelScope.launch { settingsRepo.toggleExcludedPackage(packageName) }
    }

    fun clearAllExcludedPackages() {
        viewModelScope.launch {
            settingsRepo.setExcludedPackages(emptySet())
            _snackbarMessages.tryEmit("Cleared app exclusion list.")
        }
    }

    fun toggleAutoTranslatePackage(packageName: String) {
        viewModelScope.launch { settingsRepo.toggleAutoTranslatePackage(packageName) }
    }

    fun clearAllAutoTranslatePackages() {
        viewModelScope.launch {
            settingsRepo.setAutoTranslatePackages(emptySet())
            _snackbarMessages.tryEmit("Cleared always-translate apps list.")
        }
    }

    fun clearTranslationCache() {
        app.translationCache.clear()
        _cacheEntryCount.value = 0
        _snackbarMessages.tryEmit("Translation cache cleared.")
    }

    private data class Quint<A, B, C, D, E>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D,
        val fifth: E
    )
}
