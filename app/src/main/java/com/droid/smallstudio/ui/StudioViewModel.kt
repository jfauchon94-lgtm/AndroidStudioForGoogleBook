package com.droid.smallstudio.ui

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.net.Uri
import android.view.DragEvent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.droid.smallstudio.data.BuildDiagnostic
import com.droid.smallstudio.data.BuildRunRecord
import com.droid.smallstudio.data.CatalogLibraryPreset
import com.droid.smallstudio.data.ConnectedPhysicalDevice
import com.droid.smallstudio.data.DaemonGateway
import com.droid.smallstudio.data.DaemonCommandBuilder
import com.droid.smallstudio.data.DaemonPairingConfig
import com.droid.smallstudio.data.DaemonStatus
import com.droid.smallstudio.data.DeployTargetMode
import com.droid.smallstudio.data.DependencyUpdate
import com.droid.smallstudio.domain.autoimport.DependencyVersionUpdater
import com.droid.smallstudio.data.DefaultHttpsMavenRepositorySearchProvider
import com.droid.smallstudio.data.ExplorerViewMode
import com.droid.smallstudio.data.GitHubSyncResult
import com.droid.smallstudio.data.HotReloadResult
import com.droid.smallstudio.data.MavenSearchArtifact
import com.droid.smallstudio.data.NetworkConnectivityObserver
import com.droid.smallstudio.data.PaletteDockPosition
import com.droid.smallstudio.data.ProjectFileEntry
import com.droid.smallstudio.data.StudioWorkspaceRepository
import com.droid.smallstudio.data.WorkspaceProject
import com.droid.smallstudio.domain.autoimport.AmbiguousSymbol
import com.droid.smallstudio.domain.autoimport.AutoImportEngine
import com.droid.smallstudio.domain.autoimport.CursorImportAction
import com.droid.smallstudio.domain.autoimport.DeclaredLibrary
import com.droid.smallstudio.domain.autoimport.GradleBuildFileUpdater
import com.droid.smallstudio.domain.autoimport.GradleDependencyParser
import com.droid.smallstudio.domain.autoimport.KmpTargetSourceSet
import com.droid.smallstudio.domain.autoimport.KotlinCodeFormatter
import com.droid.smallstudio.domain.autoimport.KotlinQuickFixEngine
import com.droid.smallstudio.domain.autoimport.SymbolEntry
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class StudioSection(val shortLabel: String) {
    PROJECT("Projet"),
    EDITOR("Code"),
    BUILD("Build"),
    DAEMON("Démon")
}

enum class InspectorTab(val label: String) {
    PREVIEW("Aperçu"),
    LIBRARIES("Librairies"),
    BUILD_DEPLOY("Build")
}

enum class FileFilterChip(val label: String) {
    ALL("Tous"),
    KOTLIN("Kotlin"),
    COMPOSE("Compose"),
    GRADLE("Gradle")
}

data class StudioUiState(
    val projects: List<WorkspaceProject> = emptyList(),
    val activeProject: WorkspaceProject? = null,
    val files: List<ProjectFileEntry> = emptyList(),
    val fileFilter: FileFilterChip = FileFilterChip.ALL,
    val searchQuery: String = "",
    val selectedFilePaths: Set<String> = emptySet(),
    val lastClickedFilePath: String? = null,
    val openTabs: List<String> = emptyList(),
    val activeFilePath: String? = null,
    val activeEditorCode: String = "",
    val dirtyFiles: Map<String, String> = emptyMap(),
    val autoImportOnTheFly: Boolean = true,
    val completionPrefix: String = "",
    val completionSuggestions: List<SymbolEntry> = emptyList(),
    val ambiguousImports: List<AmbiguousSymbol> = emptyList(),
    val composablePreviews: List<String> = emptyList(),
    val declaredLibraries: List<DeclaredLibrary> = emptyList(),
    val libraryPresets: List<CatalogLibraryPreset> = emptyList(),
    val downloadedCoordinates: Set<String> = emptySet(),
    val availableKmpTargets: List<KmpTargetSourceSet> = listOf(KmpTargetSourceSet.ANDROID_APP),
    val selectedKmpTarget: KmpTargetSourceSet = KmpTargetSourceSet.ANDROID_APP,
    val useVersionCatalogWhenAvailable: Boolean = true,
    val hasVersionCatalogFile: Boolean = false,
    val primaryBuildGradlePath: String = "app/build.gradle.kts",
    val isDownloadingLibrary: Boolean = false,
    val mavenSearchQuery: String = "",
    val mavenSearchResults: List<MavenSearchArtifact> = emptyList(),
    val isSearchingMaven: Boolean = false,
    val availableUpdates: List<DependencyUpdate> = emptyList(),
    val isCheckingUpdates: Boolean = false,
    val updatesCheckedOnce: Boolean = false,
    val connectedDevices: List<ConnectedPhysicalDevice> = emptyList(),
    val selectedDeviceSerial: String? = null,
    val deployTargetMode: DeployTargetMode = DeployTargetMode.BOTH,
    val autoHotReloadEnabled: Boolean = false,
    val isHotReloading: Boolean = false,
    val hotReloadCount: Int = 0,
    val lastHotReloadResult: HotReloadResult? = null,
    val indexedSymbolCount: Int = 0,
    val isComposeMultiplatform: Boolean = false,
    val activeSection: StudioSection = StudioSection.EDITOR,
    val inspectorTab: InspectorTab = InspectorTab.PREVIEW,
    val explorerViewMode: ExplorerViewMode = ExplorerViewMode.LIST,
    val paletteDockPosition: PaletteDockPosition = PaletteDockPosition.TOP,
    val editorFontScale: Float = 1.0f,
    val isNetworkOnline: Boolean = true,
    val daemonConfig: DaemonPairingConfig = DaemonPairingConfig(),
    val daemonStatus: DaemonStatus = DaemonStatus(
        connected = false,
        transportLabel = "Vérificateur local"
    ),
    val isBuilding: Boolean = false,
    val isFixingWithGemini: Boolean = false,
    val isRunningAiPrompt: Boolean = false,
    val pendingGeminiSharePrompt: String? = null,
    val latestBuild: BuildRunRecord? = null,
    val buildHistory: List<BuildRunRecord> = emptyList(),
    val formattingDiagnostics: List<BuildDiagnostic> = emptyList(),
    val gitHubRepoUrl: String = "https://github.com/jfauchon94-lgtm/test",
    val gitHubOwnerLogin: String = "jfauchon94-lgtm",
    val gitHubBranch: String = "main",
    val gitHubToken: String = "",
    val isPushingToGitHub: Boolean = false,
    val lastGitHubResult: GitHubSyncResult? = null,
    val statusBannerMessage: String? = null,
    val jumpToLineRequest: Int? = null
)

class StudioViewModel(
    private val repository: StudioWorkspaceRepository,
    private val daemonGateway: DaemonGateway,
    private val networkObserver: NetworkConnectivityObserver? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val hotReloadDebounceMs: Long = 1_100L
) : ViewModel() {

    private val autoImportEngine = AutoImportEngine()
    private val _uiState = MutableStateFlow(StudioUiState())
    val uiState: StateFlow<StudioUiState> = _uiState.asStateFlow()
    private var hotReloadJob: Job? = null
    private var mavenSearchJob: Job? = null
    private var formatCheckJob: Job? = null
    internal var formatCheckDebounceMs: Long = 220L

    init {
        initializeWorkspace()
        refreshDaemonConnection()
        if (networkObserver != null) {
            viewModelScope.launch {
                networkObserver.observeOnlineStatus().collect { online ->
                    _uiState.update { it.copy(isNetworkOnline = online) }
                }
            }
        }
    }

    fun initializeWorkspace(initialProjectId: String? = null, initialFilePath: String? = null) {
        val projects = repository.listProjects()
        val savedActiveId = repository.loadUiPreference("active_project_id", "")
        val chosenProject = when {
            !initialProjectId.isNullOrBlank() -> projects.firstOrNull { it.id == initialProjectId }
            savedActiveId.isNotBlank() -> projects.firstOrNull { it.id == savedActiveId }
            else -> null
        }
        val savedDaemon = repository.loadDaemonConfig()
        val savedDock = runCatching {
            PaletteDockPosition.valueOf(repository.loadUiPreference("dock_pos", PaletteDockPosition.TOP.name))
        }.getOrDefault(PaletteDockPosition.TOP)
        val savedViewMode = runCatching {
            ExplorerViewMode.valueOf(repository.loadUiPreference("view_mode", ExplorerViewMode.LIST.name))
        }.getOrDefault(ExplorerViewMode.LIST)
        val savedAutoImport = repository.loadUiPreference("auto_import_fly", "true").toBoolean()
        val savedAutoHotReload = repository.loadUiPreference("auto_hot_reload", "false").toBoolean()
        val savedDeviceSerial = repository.loadUiPreference("selected_device_serial", "").ifBlank { null }
        val savedDeployTarget = runCatching {
            DeployTargetMode.valueOf(repository.loadUiPreference("deploy_target_mode", DeployTargetMode.BOTH.name))
        }.getOrDefault(DeployTargetMode.BOTH)
        val savedGitHubRepo = repository.loadUiPreference("github_repo_url", "https://github.com/jfauchon94-lgtm/test")
        val savedGitHubOwner = repository.loadUiPreference("github_owner_login", "jfauchon94-lgtm")
        val savedGitHubBranch = repository.loadUiPreference("github_branch", "main")
        val savedGitHubToken = repository.loadUiPreference("github_token", "")

        if (chosenProject == null) {
            _uiState.update {
                it.copy(
                    projects = projects,
                    activeProject = null,
                    files = emptyList(),
                    selectedFilePaths = emptySet(),
                    lastClickedFilePath = null,
                    openTabs = emptyList(),
                    activeFilePath = null,
                    activeEditorCode = "",
                    dirtyFiles = emptyMap(),
                    libraryPresets = repository.mavenLibraryManager.presetCatalog(),
                    downloadedCoordinates = repository.mavenLibraryManager.listDownloadedCoordinates(),
                    daemonConfig = savedDaemon,
                    paletteDockPosition = savedDock,
                    explorerViewMode = savedViewMode,
                    autoImportOnTheFly = savedAutoImport,
                    autoHotReloadEnabled = savedAutoHotReload,
                    selectedDeviceSerial = savedDeviceSerial,
                    deployTargetMode = savedDeployTarget,
                    gitHubRepoUrl = savedGitHubRepo,
                    gitHubOwnerLogin = savedGitHubOwner,
                    gitHubBranch = savedGitHubBranch,
                    gitHubToken = savedGitHubToken
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                autoHotReloadEnabled = savedAutoHotReload,
                selectedDeviceSerial = savedDeviceSerial,
                deployTargetMode = savedDeployTarget,
                gitHubRepoUrl = savedGitHubRepo,
                gitHubOwnerLogin = savedGitHubOwner,
                gitHubBranch = savedGitHubBranch,
                gitHubToken = savedGitHubToken
            )
        }
        loadProjectInternal(
            project = chosenProject,
            allProjects = projects,
            preferredFile = initialFilePath,
            daemonConfig = savedDaemon,
            dockPosition = savedDock,
            viewMode = savedViewMode,
            autoImportOnFly = savedAutoImport
        )
    }

    private fun loadProjectInternal(
        project: WorkspaceProject,
        allProjects: List<WorkspaceProject> = repository.listProjects(),
        preferredFile: String? = null,
        daemonConfig: DaemonPairingConfig = _uiState.value.daemonConfig,
        dockPosition: PaletteDockPosition = _uiState.value.paletteDockPosition,
        viewMode: ExplorerViewMode = _uiState.value.explorerViewMode,
        autoImportOnFly: Boolean = _uiState.value.autoImportOnTheFly
    ) {
        repository.saveUiPreference("active_project_id", project.id)
        val files = repository.listFiles(project.id)
        val lastOpenedForProject = repository.loadUiPreference("last_file_${project.id}", "")
        val defaultOpen = preferredFile?.takeIf { pref -> files.any { it.relativePath == pref } }
            ?: lastOpenedForProject.takeIf { it.isNotBlank() && files.any { f -> f.relativePath == it } }
            ?: files.firstOrNull { it.relativePath.endsWith("Screen.kt") || it.relativePath.endsWith("Board.kt") }?.relativePath
            ?: files.firstOrNull { it.relativePath.endsWith(".kt") }?.relativePath
            ?: files.firstOrNull()?.relativePath

        if (defaultOpen != null) {
            repository.saveUiPreference("last_file_${project.id}", defaultOpen)
        }

        val initialTabs = listOfNotNull(defaultOpen)
        val activeCode = if (defaultOpen != null) repository.readFile(project.id, defaultOpen) else ""
        reindexProject(project.id, activeOverridePath = defaultOpen, activeOverrideCode = activeCode)

        val previews = autoImportEngine.extractComposablePreviews(activeCode)
        val history = repository.getBuildHistory(project.name)
        val isCmp = project.isComposeMultiplatform || autoImportEngine.isComposeMultiplatformDetected()
        val primaryGradlePath = repository.locatePrimaryBuildGradlePath(project.id, isCmp)
        val primaryGradleCode = repository.readFile(project.id, primaryGradlePath)
        val hasToml = repository.locateVersionCatalogTomlPath(project.id) != null
        val kmpTargets = if (isCmp) {
            GradleBuildFileUpdater.detectKmpTargetsInBuildScript(primaryGradleCode)
        } else {
            listOf(KmpTargetSourceSet.ANDROID_APP)
        }

        _uiState.update {
            it.copy(
                projects = allProjects,
                activeProject = project,
                files = files,
                selectedFilePaths = setOfNotNull(defaultOpen),
                lastClickedFilePath = defaultOpen,
                openTabs = initialTabs,
                activeFilePath = defaultOpen,
                activeEditorCode = activeCode,
                dirtyFiles = emptyMap(),
                formattingDiagnostics = if (defaultOpen != null) {
                    KotlinCodeFormatter.checkFormatting(defaultOpen, activeCode)
                } else {
                    emptyList()
                },
                completionPrefix = "",
                completionSuggestions = emptyList(),
                ambiguousImports = emptyList(),
                composablePreviews = previews,
                declaredLibraries = autoImportEngine.getDeclaredLibraries(),
                libraryPresets = repository.mavenLibraryManager.presetCatalog(),
                downloadedCoordinates = repository.mavenLibraryManager.listDownloadedCoordinates(),
                availableKmpTargets = kmpTargets,
                selectedKmpTarget = kmpTargets.firstOrNull() ?: KmpTargetSourceSet.ANDROID_APP,
                hasVersionCatalogFile = hasToml,
                primaryBuildGradlePath = primaryGradlePath,
                indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                isComposeMultiplatform = isCmp,
                daemonConfig = daemonConfig,
                paletteDockPosition = dockPosition,
                explorerViewMode = viewMode,
                autoImportOnTheFly = autoImportOnFly,
                buildHistory = history,
                latestBuild = history.firstOrNull()
            )
        }
    }

    fun closeActiveProject() {
        hotReloadJob?.cancel()
        hotReloadJob = null
        saveDirtyFilesSync()
        repository.saveUiPreference("active_project_id", "")
        val remainingProjects = repository.listProjects()
        _uiState.update {
            it.copy(
                projects = remainingProjects,
                activeProject = null,
                files = emptyList(),
                selectedFilePaths = emptySet(),
                lastClickedFilePath = null,
                openTabs = emptyList(),
                activeFilePath = null,
                activeEditorCode = "",
                formattingDiagnostics = emptyList(),
                dirtyFiles = emptyMap(),
                completionPrefix = "",
                completionSuggestions = emptyList(),
                ambiguousImports = emptyList(),
                composablePreviews = emptyList(),
                declaredLibraries = emptyList(),
                statusBannerMessage = "Projet fermé."
            )
        }
    }

    fun checkDependencyUpdates() {
        val state = _uiState.value
        if (state.activeProject == null || state.isCheckingUpdates) return
        val libs = state.declaredLibraries.filter { !it.version.isNullOrBlank() }
            .distinctBy { it.coordinateKey }
        _uiState.update { it.copy(isCheckingUpdates = true) }
        viewModelScope.launch {
            val updates = mutableListOf<DependencyUpdate>()
            for (lib in libs) {
                val current = lib.version ?: continue
                val latest = runCatching {
                    repository.mavenLibraryManager.latestVersions(lib.group, lib.artifact)
                }.getOrNull() ?: continue
                val (stable, preview) = latest
                val newestStable = stable?.takeIf {
                    DefaultHttpsMavenRepositorySearchProvider.compareVersions(it, current) > 0
                }
                val newestPreview = preview?.takeIf {
                    DefaultHttpsMavenRepositorySearchProvider.compareVersions(it, current) > 0
                }
                if (newestStable != null || newestPreview != null) {
                    updates.add(DependencyUpdate(lib.group, lib.artifact, current, newestStable, newestPreview))
                }
            }
            _uiState.update {
                it.copy(
                    isCheckingUpdates = false,
                    updatesCheckedOnce = true,
                    availableUpdates = updates,
                    statusBannerMessage = if (updates.isEmpty()) {
                        "Toutes les dépendances sont à jour."
                    } else {
                        "${updates.size} mise(s) à jour disponible(s)."
                    }
                )
            }
        }
    }

    fun applyDependencyUpdate(update: DependencyUpdate, newVersion: String) {
        val project = _uiState.value.activeProject ?: return
        saveDirtyFilesSync()
        val files = repository.readAllProjectTextFiles(project.id)
            .filterKeys { it.endsWith(".toml") || it.endsWith(".gradle.kts") || it.endsWith(".gradle") }
        val changed = DependencyVersionUpdater.applyUpdate(files, update.group, update.artifact, newVersion)
        if (changed.isEmpty()) {
            _uiState.update { it.copy(statusBannerMessage = "Version de ${update.coordinateKey} introuvable dans les fichiers Gradle.") }
            return
        }
        for ((path, content) in changed) repository.writeFile(project.id, path, content)
        reindexProject(project.id)
        val refreshedActive = _uiState.value.activeFilePath?.let { repository.readFile(project.id, it) }
        _uiState.update {
            it.copy(
                files = repository.listFiles(project.id),
                activeEditorCode = refreshedActive ?: it.activeEditorCode,
                declaredLibraries = autoImportEngine.getDeclaredLibraries(),
                indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                availableUpdates = it.availableUpdates.filterNot { u -> u.coordinateKey == update.coordinateKey },
                statusBannerMessage = "${update.coordinateKey} : ${update.currentVersion} → $newVersion (${changed.keys.joinToString { f -> f.substringAfterLast('/') }})."
            )
        }
    }

    fun setMavenSearchQuery(query: String) {
        _uiState.update { it.copy(mavenSearchQuery = query) }
    }

    fun searchMavenRepositories(query: String = _uiState.value.mavenSearchQuery) {
        mavenSearchJob?.cancel()
        _uiState.update {
            it.copy(
                mavenSearchQuery = query,
                isSearchingMaven = true
            )
        }
        mavenSearchJob = viewModelScope.launch {
            val results = runCatching {
                repository.mavenLibraryManager.searchMavenRepositories(query)
            }.getOrDefault(emptyList())
            _uiState.update {
                it.copy(
                    isSearchingMaven = false,
                    mavenSearchResults = results,
                    statusBannerMessage = if (query.isNotBlank()) {
                        "${results.size} bibliothèque(s) trouvée(s) dans Maven pour « ${query.trim()} »."
                    } else {
                        it.statusBannerMessage
                    }
                )
            }
        }
    }

    fun refreshConnectedDevices() {
        val config = _uiState.value.daemonConfig
        viewModelScope.launch {
            val devices = runCatching {
                daemonGateway.listConnectedDevices(config)
            }.getOrDefault(emptyList())
            _uiState.update { state ->
                val currentSel = state.selectedDeviceSerial
                val nextSel = when {
                    currentSel != null && devices.any { it.serial == currentSel } -> currentSel
                    currentSel != null && devices.isEmpty() -> currentSel
                    else -> devices.firstOrNull { it.isOnline }?.serial ?: devices.firstOrNull()?.serial
                }
                state.copy(
                    connectedDevices = devices,
                    selectedDeviceSerial = nextSel
                )
            }
        }
    }

    fun selectTargetDevice(serial: String) {
        repository.saveUiPreference("selected_device_serial", serial)
        _uiState.update {
            it.copy(
                selectedDeviceSerial = serial,
                statusBannerMessage = "Appareil cible sélectionné : $serial"
            )
        }
    }

    fun pairWirelessDevice(hostPort: String, pairingCode: String) {
        val cleanHostPort = hostPort.trim()
        val cleanCode = pairingCode.trim()
        if (cleanHostPort.isEmpty() || cleanCode.isEmpty()) {
            _uiState.update {
                it.copy(statusBannerMessage = "Renseignez IP:Port d'appairage et le code Wi-Fi à 6 chiffres.")
            }
            return
        }
        val config = _uiState.value.daemonConfig
        viewModelScope.launch {
            val (ok, msg) = daemonGateway.pairWirelessDevice(config, cleanHostPort, cleanCode)
            _uiState.update {
                it.copy(
                    statusBannerMessage = if (ok) {
                        "Appairage sans fil réussi ($cleanHostPort)."
                    } else {
                        msg
                    }
                )
            }
        }
    }

    fun connectWirelessDevice(hostPort: String) {
        val cleanHostPort = hostPort.trim()
        if (cleanHostPort.isEmpty()) {
            _uiState.update {
                it.copy(statusBannerMessage = "Renseignez IP:Port de débogage sans fil (ex. 192.168.1.45:41555).")
            }
            return
        }
        val config = _uiState.value.daemonConfig
        viewModelScope.launch {
            val (ok, msg) = daemonGateway.connectWirelessDevice(config, cleanHostPort)
            val devices = runCatching {
                daemonGateway.listConnectedDevices(config)
            }.getOrDefault(_uiState.value.connectedDevices)
            _uiState.update { state ->
                val autoPicked = if (ok && devices.any { it.serial == cleanHostPort }) {
                    cleanHostPort
                } else {
                    state.selectedDeviceSerial ?: devices.firstOrNull { it.isOnline }?.serial
                }
                state.copy(
                    connectedDevices = devices,
                    selectedDeviceSerial = autoPicked,
                    statusBannerMessage = if (ok) {
                        "Connecté sans fil à $cleanHostPort."
                    } else {
                        msg
                    }
                )
            }
        }
    }

    fun disconnectWirelessDevice(hostPort: String) {
        val cleanHostPort = hostPort.trim()
        if (cleanHostPort.isEmpty()) return
        val config = _uiState.value.daemonConfig
        viewModelScope.launch {
            val (_, msg) = daemonGateway.disconnectWirelessDevice(config, cleanHostPort)
            val devices = runCatching {
                daemonGateway.listConnectedDevices(config)
            }.getOrDefault(emptyList())
            _uiState.update { state ->
                state.copy(
                    connectedDevices = devices,
                    selectedDeviceSerial = state.selectedDeviceSerial.takeIf { sel ->
                        devices.any { it.serial == sel }
                    } ?: devices.firstOrNull { it.isOnline }?.serial,
                    statusBannerMessage = msg
                )
            }
        }
    }

    fun setDeployTargetMode(mode: DeployTargetMode) {
        repository.saveUiPreference("deploy_target_mode", mode.name)
        _uiState.update {
            it.copy(
                deployTargetMode = mode,
                statusBannerMessage = "Destination de déploiement : ${mode.fullLabel}"
            )
        }
    }

    fun setAutoHotReloadEnabled(enabled: Boolean) {
        repository.saveUiPreference("auto_hot_reload", enabled.toString())
        if (!enabled) {
            hotReloadJob?.cancel()
            hotReloadJob = null
        }
        _uiState.update {
            it.copy(
                autoHotReloadEnabled = enabled,
                statusBannerMessage = if (enabled) {
                    "Apply Changes automatique activé (USB / Sans fil)."
                } else {
                    "Apply Changes automatique désactivé."
                }
            )
        }
    }

    fun triggerHotReloadNow() {
        hotReloadJob?.cancel()
        hotReloadJob = viewModelScope.launch {
            executeHotReloadInternal()
        }
    }

    private fun scheduleDebouncedHotReload() {
        if (!_uiState.value.autoHotReloadEnabled) return
        if (_uiState.value.activeProject == null) return
        hotReloadJob?.cancel()
        hotReloadJob = viewModelScope.launch {
            if (hotReloadDebounceMs > 0L) {
                delay(hotReloadDebounceMs)
            }
            executeHotReloadInternal()
        }
    }

    private suspend fun executeHotReloadInternal() {
        val state = _uiState.value
        val project = state.activeProject ?: return
        // Ensure all unambiguous & delegate imports (e.g. getValue/setValue for `by remember`) are present before Apply Changes
        if (state.autoImportOnTheFly && state.activeFilePath?.endsWith(".kt") == true) {
            val activePath = state.activeFilePath
            val autoRes = autoImportEngine.applyUnambiguousAutoImports(state.activeEditorCode)
            if (autoRes.addedImports.isNotEmpty()) {
                _uiState.update {
                    it.copy(
                        activeEditorCode = autoRes.updatedCode,
                        dirtyFiles = it.dirtyFiles + (activePath to autoRes.updatedCode),
                        ambiguousImports = autoRes.ambiguousSymbols
                    )
                }
            }
        }
        val effectiveState = _uiState.value
        val mode = effectiveState.deployTargetMode
        val deployGoogleBook = mode == DeployTargetMode.GOOGLEBOOK_ONLY || mode == DeployTargetMode.BOTH
        val deployPhysical = mode == DeployTargetMode.PHYSICAL_DEVICE_ONLY || mode == DeployTargetMode.BOTH
        val targetSerial = if (!deployPhysical) {
            "googlebook_only"
        } else {
            effectiveState.selectedDeviceSerial
                ?: effectiveState.connectedDevices.firstOrNull { it.isOnline }?.serial
                ?: "auto"
        }

        val currentDirty = effectiveState.dirtyFiles
        for ((relPath, content) in currentDirty) {
            repository.writeFile(project.id, relPath, content)
        }
        val payloadFiles = if (!project.safTreeUri.isNullOrBlank()) {
            currentDirty
        } else {
            repository.readAllProjectTextFiles(project.id) + currentDirty
        }

        _uiState.update {
            it.copy(
                isHotReloading = true,
                dirtyFiles = emptyMap()
            )
        }

        val result = daemonGateway.triggerHotReload(
            config = resolveEffectiveDaemonConfig(project),
            deviceSerial = targetSerial,
            dirtyFiles = payloadFiles
        )

        var finalMessage = result.message
        if (result.success && deployGoogleBook) {
            val appId = result.targetPackageId ?: repository.detectProjectApplicationId(project.id)
            if (result.injectionMode == "CODE_INJECTION" && !result.patchLocalPath.isNullOrBlank()) {
                val injectOutcome = repository.localDeployer.injectCodePatchLocally(
                    patchFile = File(result.patchLocalPath),
                    targetPackageId = appId,
                    reloadSequence = result.reloadSequence.coerceAtLeast(1)
                )
                if (injectOutcome.started) {
                    finalMessage = if (result.deviceSerial.isNotBlank()) {
                        "$finalMessage · ${injectOutcome.message}"
                    } else {
                        injectOutcome.message
                    }
                } else if (result.deviceSerial.isBlank() && injectOutcome.message.isNotBlank()) {
                    finalMessage = injectOutcome.message
                }

                if (repository.localDeployer.isPackageInstalled(appId) &&
                    !result.deviceSerial.contains("127.0.0.1") &&
                    !result.deviceSerial.contains("localhost")
                ) {
                    val effectiveCfg = resolveEffectiveDaemonConfig(project)
                    viewModelScope.launch {
                        val bgBuild = runCatching {
                            daemonGateway.triggerBuild(
                                config = effectiveCfg,
                                taskName = "assembleDebug",
                                dirtyFiles = emptyMap()
                            )
                        }.getOrNull()
                        if (bgBuild != null && bgBuild.success && bgBuild.apk != null) {
                            repository.localDeployer.installAndLaunchApk(
                                apkFile = File(bgBuild.apk.localPath),
                                targetPackageId = appId
                            ) { asyncMsg ->
                                _uiState.update { it.copy(statusBannerMessage = asyncMsg) }
                            }
                        }
                    }
                }
            } else if (result.apk != null) {
                val localOutcome = repository.localDeployer.installAndLaunchApk(
                    apkFile = File(result.apk.localPath),
                    targetPackageId = appId
                ) { asyncMsg ->
                    _uiState.update { it.copy(statusBannerMessage = asyncMsg) }
                }
                if (localOutcome.started && !finalMessage.contains("GoogleBook")) {
                    finalMessage = "$finalMessage · ${localOutcome.message}"
                }
            }
        }

        _uiState.update { prev ->
            val updatedCount = if (result.success) {
                maxOf(result.reloadSequence, prev.hotReloadCount + 1)
            } else {
                prev.hotReloadCount
            }
            prev.copy(
                isHotReloading = false,
                hotReloadCount = updatedCount,
                lastHotReloadResult = result,
                statusBannerMessage = finalMessage
            )
        }
    }

    fun restartActivityNow() {
        val state = _uiState.value
        val project = state.activeProject ?: return
        val mode = state.deployTargetMode
        val restartGoogleBook = mode == DeployTargetMode.GOOGLEBOOK_ONLY || mode == DeployTargetMode.BOTH
        val restartPhysical = mode == DeployTargetMode.PHYSICAL_DEVICE_ONLY || mode == DeployTargetMode.BOTH
        val targetSerial = state.selectedDeviceSerial
            ?: state.connectedDevices.firstOrNull { it.isOnline }?.serial
            ?: "auto"
        val appId = repository.detectProjectApplicationId(project.id)

        viewModelScope.launch {
            val localOutcome = if (restartGoogleBook) {
                repository.localDeployer.restartInstalledActivity(appId)
            } else null
            val (remoteOk, remoteMsg) = if (restartPhysical) {
                runCatching {
                    daemonGateway.restartRemoteActivity(resolveEffectiveDaemonConfig(project), targetSerial)
                }.getOrDefault(false to "")
            } else false to ""

            val combined = buildList {
                if (localOutcome != null && localOutcome.launched) add(localOutcome.message)
                if (remoteOk && remoteMsg.isNotBlank()) add(remoteMsg)
            }.joinToString(" · ").ifBlank {
                localOutcome?.message ?: remoteMsg.ifBlank { "Aucune cible active pour redémarrer." }
            }

            _uiState.update { it.copy(statusBannerMessage = combined) }
        }
    }

    fun selectProject(projectId: String) {
        saveDirtyFilesSync()
        val project = repository.listProjects().firstOrNull { it.id == projectId } ?: return
        loadProjectInternal(project)
    }

    fun createNewProject(name: String, isCmp: Boolean) {
        saveDirtyFilesSync()
        val created = repository.createNewProject(name, isCmp)
        loadProjectInternal(created)
        _uiState.update { it.copy(statusBannerMessage = "Projet ${created.name} créé.") }
    }

    fun selectSection(section: StudioSection) {
        _uiState.update { it.copy(activeSection = section) }
    }

    fun selectInspectorTab(tab: InspectorTab) {
        _uiState.update { it.copy(inspectorTab = tab) }
    }

    fun openLibrariesManager() {
        _uiState.update {
            it.copy(
                activeSection = StudioSection.BUILD,
                inspectorTab = InspectorTab.LIBRARIES
            )
        }
    }

    fun setSelectedKmpTarget(target: KmpTargetSourceSet) {
        _uiState.update { it.copy(selectedKmpTarget = target) }
    }

    fun setUseVersionCatalogWhenAvailable(enabled: Boolean) {
        _uiState.update { it.copy(useVersionCatalogWhenAvailable = enabled) }
    }

    fun downloadAndInstallLibrary(
        group: String,
        artifact: String,
        version: String,
        targetOverride: KmpTargetSourceSet? = null
    ) {
        val state = _uiState.value
        val project = state.activeProject ?: return
        val cleanGroup = group.trim()
        val cleanArt = artifact.trim()
        val cleanVer = version.trim()
        if (cleanGroup.isEmpty() || cleanArt.isEmpty() || cleanVer.isEmpty()) {
            _uiState.update {
                it.copy(statusBannerMessage = "Veuillez renseigner group:artifact:version.")
            }
            return
        }

        val chosenTarget = if (state.isComposeMultiplatform) {
            targetOverride?.takeIf { it != KmpTargetSourceSet.ANDROID_APP } ?: state.selectedKmpTarget
        } else {
            KmpTargetSourceSet.ANDROID_APP
        }

        saveDirtyFilesSync()
        _uiState.update {
            it.copy(
                isDownloadingLibrary = true,
                statusBannerMessage = "Téléchargement HTTPS de $cleanGroup:$cleanArt:$cleanVer..."
            )
        }

        viewModelScope.launch {
            val dlResult = runCatching {
                repository.mavenLibraryManager.downloadAndIndexLibrary(cleanGroup, cleanArt, cleanVer)
            }

            val writePair = withContext(ioDispatcher) {
                repository.addLibraryToProjectBuildFiles(
                    projectId = project.id,
                    group = cleanGroup,
                    artifact = cleanArt,
                    version = cleanVer,
                    isComposeMultiplatform = state.isComposeMultiplatform,
                    targetSourceSet = chosenTarget,
                    useVersionCatalogIfPresent = state.useVersionCatalogWhenAvailable && state.hasVersionCatalogFile
                )
            }

            val (buildGradlePath, writeResult) = writePair
            reindexProject(project.id)

            val refreshedFiles = repository.listFiles(project.id)
            val currentActivePath = _uiState.value.activeFilePath
            val refreshedActiveCode = if (currentActivePath != null) {
                repository.readFile(project.id, currentActivePath)
            } else ""

            val message = dlResult.fold(
                onSuccess = { dl ->
                    val targetDesc = if (state.isComposeMultiplatform) {
                        "$buildGradlePath (${chosenTarget.sourceSetName})"
                    } else {
                        buildGradlePath
                    }
                    if (writeResult.alreadyPresent) {
                        "Librairie $cleanArt:$cleanVer indexée (${dl.extractedSymbols.size} symboles, déjà présente dans $targetDesc)."
                    } else {
                        "Librairie $cleanArt:$cleanVer téléchargée (${dl.extractedSymbols.size} symboles) et inscrite dans $targetDesc."
                    }
                },
                onFailure = { err ->
                    val targetDesc = if (state.isComposeMultiplatform) {
                        "$buildGradlePath (${chosenTarget.sourceSetName})"
                    } else {
                        buildGradlePath
                    }
                    "Inscrite dans $targetDesc ; téléchargement direct indisponible (${err.message})."
                }
            )

            _uiState.update {
                it.copy(
                    isDownloadingLibrary = false,
                    files = refreshedFiles,
                    activeEditorCode = refreshedActiveCode,
                    declaredLibraries = autoImportEngine.getDeclaredLibraries(),
                    downloadedCoordinates = repository.mavenLibraryManager.listDownloadedCoordinates(),
                    indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                    statusBannerMessage = message
                )
            }
        }
    }

    fun setFileFilter(filter: FileFilterChip) {
        _uiState.update { it.copy(fileFilter = filter) }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setExplorerViewMode(mode: ExplorerViewMode) {
        repository.saveUiPreference("view_mode", mode.name)
        _uiState.update { it.copy(explorerViewMode = mode) }
    }

    fun setPaletteDockPosition(position: PaletteDockPosition) {
        repository.saveUiPreference("dock_pos", position.name)
        _uiState.update { it.copy(paletteDockPosition = position) }
    }

    fun setAutoImportOnTheFly(enabled: Boolean) {
        repository.saveUiPreference("auto_import_fly", enabled.toString())
        _uiState.update { it.copy(autoImportOnTheFly = enabled) }
    }

    fun adjustEditorZoom(scaleFactor: Float) {
        _uiState.update {
            val next = (it.editorFontScale * scaleFactor).coerceIn(0.75f, 1.85f)
            it.copy(editorFontScale = next)
        }
    }

    fun openFile(
        relativePath: String,
        ctrlHeld: Boolean = false,
        shiftHeld: Boolean = false,
        lineToJump: Int? = null
    ) {
        val state = _uiState.value
        val project = state.activeProject ?: return

        val visiblePaths = filteredFiles(state).map { it.relativePath }
        val newSelection = when {
            shiftHeld && state.lastClickedFilePath != null -> {
                val a = visiblePaths.indexOf(state.lastClickedFilePath)
                val b = visiblePaths.indexOf(relativePath)
                if (a >= 0 && b >= 0) {
                    val range = if (a <= b) a..b else b..a
                    visiblePaths.slice(range).toSet()
                } else setOf(relativePath)
            }
            ctrlHeld -> {
                if (state.selectedFilePaths.contains(relativePath) && state.selectedFilePaths.size > 1) {
                    state.selectedFilePaths - relativePath
                } else {
                    state.selectedFilePaths + relativePath
                }
            }
            else -> setOf(relativePath)
        }

        if (ctrlHeld && newSelection.size > 1 && relativePath != state.activeFilePath) {
            _uiState.update {
                it.copy(selectedFilePaths = newSelection, lastClickedFilePath = relativePath)
            }
            return
        }

        val updatedTabs = if (state.openTabs.contains(relativePath)) {
            state.openTabs
        } else {
            state.openTabs + relativePath
        }
        val code = state.dirtyFiles[relativePath] ?: repository.readFile(project.id, relativePath)
        val previews = autoImportEngine.extractComposablePreviews(code)
        val formatIssues = KotlinCodeFormatter.checkFormatting(relativePath, code)
        repository.saveUiPreference("last_file_${project.id}", relativePath)

        _uiState.update {
            it.copy(
                selectedFilePaths = newSelection,
                lastClickedFilePath = relativePath,
                openTabs = updatedTabs,
                activeFilePath = relativePath,
                activeEditorCode = code,
                formattingDiagnostics = formatIssues,
                completionPrefix = "",
                completionSuggestions = emptyList(),
                composablePreviews = previews,
                activeSection = if (it.activeSection == StudioSection.PROJECT) StudioSection.EDITOR else it.activeSection,
                jumpToLineRequest = lineToJump
            )
        }
    }

    fun clearJumpToLineRequest() {
        _uiState.update { it.copy(jumpToLineRequest = null) }
    }

    fun closeTab(relativePath: String) {
        val state = _uiState.value
        val project = state.activeProject ?: return
        state.dirtyFiles[relativePath]?.let { dirtyContent ->
            repository.writeFile(project.id, relativePath, dirtyContent)
        }
        val remainingTabs = state.openTabs.filter { it != relativePath }
        val nextActive = if (state.activeFilePath == relativePath) {
            remainingTabs.lastOrNull()
        } else {
            state.activeFilePath
        }
        val nextCode = if (nextActive != null) {
            repository.saveUiPreference("last_file_${project.id}", nextActive)
            state.dirtyFiles[nextActive] ?: repository.readFile(project.id, nextActive)
        } else ""

        _uiState.update {
            it.copy(
                openTabs = remainingTabs,
                activeFilePath = nextActive,
                activeEditorCode = nextCode,
                dirtyFiles = it.dirtyFiles - relativePath,
                formattingDiagnostics = if (nextActive != null) {
                    KotlinCodeFormatter.checkFormatting(nextActive, nextCode)
                } else {
                    emptyList()
                },
                composablePreviews = autoImportEngine.extractComposablePreviews(nextCode)
            )
        }
    }

    fun onEditorCodeChanged(newCode: String, cursorOffset: Int) {
        val state = _uiState.value
        val project = state.activeProject ?: return
        val activeFile = state.activeFilePath ?: return

        var workingCode = newCode
        var addedBanner: String? = null
        var ambiguous: List<AmbiguousSymbol> = state.ambiguousImports

        // Compute word prefix before cursor for live auto-import completion
        val prefix = extractIdentifierPrefixBeforeCursor(workingCode, cursorOffset)
        val currentPkg = extractPackageLine(workingCode)
        val currentImports = workingCode.lines()
            .map { it.trim() }
            .filter { it.startsWith("import ") }
            .map { it.removePrefix("import ").trim() }
            .toSet()

        // When user finishes a statement, block, or call and auto-import on-the-fly is enabled
        val justTypedDelimiter = cursorOffset > 0 &&
            cursorOffset <= workingCode.length &&
            (workingCode[cursorOffset - 1] == '(' ||
                workingCode[cursorOffset - 1] == ')' ||
                workingCode[cursorOffset - 1] == '\n' ||
                workingCode[cursorOffset - 1] == '{' ||
                workingCode[cursorOffset - 1] == '}')

        if (state.autoImportOnTheFly && activeFile.endsWith(".kt") && justTypedDelimiter) {
            reindexProject(project.id, activeFile, workingCode)
            val autoRes = autoImportEngine.applyUnambiguousAutoImports(workingCode)
            ambiguous = autoRes.ambiguousSymbols
            if (autoRes.addedImports.isNotEmpty()) {
                workingCode = autoRes.updatedCode
                addedBanner = "Auto-import : ${autoRes.addedImports.joinToString { it.substringAfterLast('.') }}"
            }
        }

        // Re-index immediately when editing libs.versions.toml or build.gradle.kts too
        if (activeFile.endsWith(".toml") || activeFile.endsWith(".gradle.kts") || activeFile.endsWith(".gradle")) {
            reindexProject(project.id, activeFile, workingCode)
        }

        val suggestions = if (activeFile.endsWith(".kt") && prefix.length >= 2) {
            autoImportEngine.suggestCompletions(prefix, currentPkg, currentImports, limit = 8)
        } else {
            emptyList()
        }

        _uiState.update {
            it.copy(
                activeEditorCode = workingCode,
                dirtyFiles = it.dirtyFiles + (activeFile to workingCode),
                completionPrefix = prefix,
                completionSuggestions = suggestions,
                ambiguousImports = ambiguous,
                composablePreviews = autoImportEngine.extractComposablePreviews(workingCode),
                declaredLibraries = autoImportEngine.getDeclaredLibraries(),
                indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                statusBannerMessage = addedBanner ?: it.statusBannerMessage
            )
        }
        scheduleDebouncedFormattingCheck(activeFile, workingCode)
        scheduleDebouncedHotReload()
    }

    private fun scheduleDebouncedFormattingCheck(filePath: String, code: String) {
        formatCheckJob?.cancel()
        if (!KotlinCodeFormatter.isSupportedFile(filePath)) {
            if (_uiState.value.formattingDiagnostics.isNotEmpty()) {
                _uiState.update { it.copy(formattingDiagnostics = emptyList()) }
            }
            return
        }
        formatCheckJob = viewModelScope.launch {
            if (formatCheckDebounceMs > 0L) {
                delay(formatCheckDebounceMs)
            }
            val issues = KotlinCodeFormatter.checkFormatting(filePath, code)
            _uiState.update { state ->
                if (state.activeFilePath == filePath) {
                    state.copy(formattingDiagnostics = issues)
                } else {
                    state
                }
            }
        }
    }

    fun checkFormattingNow() {
        val state = _uiState.value
        val activeFile = state.activeFilePath ?: return
        if (!KotlinCodeFormatter.isSupportedFile(activeFile)) {
            _uiState.update {
                it.copy(
                    formattingDiagnostics = emptyList(),
                    statusBannerMessage = "Vérification du formatage disponible pour les fichiers .kt et .kts."
                )
            }
            return
        }
        val issues = KotlinCodeFormatter.checkFormatting(activeFile, state.activeEditorCode)
        val msg = if (issues.isEmpty()) {
            "Formatage OK : aucune remarque dans ${activeFile.substringAfterLast('/')}."
        } else {
            val first = issues.first()
            "Formatage : ${issues.size} remarque(s) (ligne ${first.line} : ${first.message.removePrefix("Formatage : ")}) — Ctrl+Alt+L pour formater."
        }
        _uiState.update {
            it.copy(
                formattingDiagnostics = issues,
                statusBannerMessage = msg
            )
        }
    }

    fun reformatActiveFileNow() {
        val state = _uiState.value
        val activeFile = state.activeFilePath ?: return
        if (!KotlinCodeFormatter.isSupportedFile(activeFile)) {
            _uiState.update {
                it.copy(statusBannerMessage = "Formatage automatique disponible pour les fichiers .kt et .kts.")
            }
            return
        }
        val result = KotlinCodeFormatter.formatKotlinCode(state.activeEditorCode)
        val remaining = KotlinCodeFormatter.checkFormatting(activeFile, result.formattedCode)
        if (result.fixesApplied == 0) {
            _uiState.update {
                it.copy(
                    formattingDiagnostics = remaining,
                    statusBannerMessage = "Code déjà bien formaté (${activeFile.substringAfterLast('/')})."
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                activeEditorCode = result.formattedCode,
                dirtyFiles = it.dirtyFiles + (activeFile to result.formattedCode),
                formattingDiagnostics = remaining,
                composablePreviews = autoImportEngine.extractComposablePreviews(result.formattedCode),
                statusBannerMessage = "Code formaté (${result.fixesApplied} correction(s)) dans ${activeFile.substringAfterLast('/')}."
            )
        }
    }

    fun applyCompletionSuggestion(symbol: SymbolEntry, cursorOffset: Int): Pair<String, Int> {
        val state = _uiState.value
        val activeFile = state.activeFilePath ?: return state.activeEditorCode to cursorOffset
        val code = state.activeEditorCode
        val safeCursor = cursorOffset.coerceIn(0, code.length)
        val prefix = extractIdentifierPrefixBeforeCursor(code, safeCursor)
        val replaceStart = (safeCursor - prefix.length).coerceAtLeast(0)

        val codeWithSymbol = code.substring(0, replaceStart) + symbol.simpleName + code.substring(safeCursor)
        val cursorAfterWord = replaceStart + symbol.simpleName.length
        val lengthBeforeImport = codeWithSymbol.length
        val finalCode = autoImportEngine.insertImport(codeWithSymbol, symbol.fqcn)
        val delta = finalCode.length - lengthBeforeImport
        val finalCursor = (cursorAfterWord + delta).coerceIn(0, finalCode.length)

        _uiState.update {
            it.copy(
                activeEditorCode = finalCode,
                dirtyFiles = it.dirtyFiles + (activeFile to finalCode),
                completionPrefix = "",
                completionSuggestions = emptyList(),
                ambiguousImports = it.ambiguousImports.filterNot { amb -> amb.simpleName == symbol.simpleName },
                composablePreviews = autoImportEngine.extractComposablePreviews(finalCode),
                statusBannerMessage = "Import ajouté : ${symbol.fqcn}"
            )
        }
        return finalCode to finalCursor
    }

    fun resolveAmbiguousImport(symbol: SymbolEntry) {
        val state = _uiState.value
        val activeFile = state.activeFilePath ?: return
        val updated = autoImportEngine.insertImport(state.activeEditorCode, symbol.fqcn)
        _uiState.update {
            it.copy(
                activeEditorCode = updated,
                dirtyFiles = it.dirtyFiles + (activeFile to updated),
                ambiguousImports = it.ambiguousImports.filterNot { a -> a.simpleName == symbol.simpleName },
                statusBannerMessage = "Import résolu : ${symbol.fqcn}"
            )
        }
    }

    /**
     * Triggered by Alt + Entrée:
     * 1. Inspects the exact identifier under the cursor (component, class, extension method, property).
     * 2. Falls back to full-file unambiguous import scan when cursor is on whitespace or already imported.
     * Returns true if an ambiguous symbol chooser should be opened immediately.
     */
    fun checkImportAtCursorOrFile(cursorOffset: Int): Boolean {
        val state = _uiState.value
        val project = state.activeProject ?: return false
        val activeFile = state.activeFilePath ?: return false
        if (!activeFile.endsWith(".kt")) return false

        reindexProject(project.id, activeFile, state.activeEditorCode)
        return when (val action = autoImportEngine.inspectSymbolAtCursor(state.activeEditorCode, cursorOffset)) {
            is CursorImportAction.ImportedSingle -> {
                _uiState.update {
                    it.copy(
                        activeEditorCode = action.updatedCode,
                        dirtyFiles = it.dirtyFiles + (activeFile to action.updatedCode),
                        ambiguousImports = it.ambiguousImports.filterNot { a -> a.simpleName == action.symbol.simpleName },
                        declaredLibraries = autoImportEngine.getDeclaredLibraries(),
                        indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                        statusBannerMessage = "Import ajouté : ${action.symbol.fqcn}"
                    )
                }
                false
            }
            is CursorImportAction.Ambiguous -> {
                _uiState.update {
                    it.copy(
                        ambiguousImports = listOf(action.ambiguousSymbol),
                        statusBannerMessage = "Choix d'import requis pour « ${action.ambiguousSymbol.simpleName} »"
                    )
                }
                true
            }
            is CursorImportAction.AlreadyImported -> {
                val autoRes = autoImportEngine.applyUnambiguousAutoImports(state.activeEditorCode)
                if (autoRes.addedImports.isNotEmpty() || autoRes.ambiguousSymbols.isNotEmpty()) {
                    _uiState.update {
                        it.copy(
                            activeEditorCode = autoRes.updatedCode,
                            dirtyFiles = it.dirtyFiles + (activeFile to autoRes.updatedCode),
                            ambiguousImports = autoRes.ambiguousSymbols,
                            statusBannerMessage = if (autoRes.addedImports.isNotEmpty()) {
                                "Imports ajoutés (${autoRes.addedImports.size})."
                            } else {
                                "${autoRes.ambiguousSymbols.size} import(s) ambigu(s) détecté(s)."
                            }
                        )
                    }
                    autoRes.ambiguousSymbols.isNotEmpty()
                } else {
                    _uiState.update {
                        it.copy(statusBannerMessage = "Déjà importé : ${action.fqcn}")
                    }
                    false
                }
            }
            is CursorImportAction.NotFound -> {
                val autoRes = autoImportEngine.applyUnambiguousAutoImports(state.activeEditorCode)
                if (autoRes.addedImports.isNotEmpty()) {
                    _uiState.update {
                        it.copy(
                            activeEditorCode = autoRes.updatedCode,
                            dirtyFiles = it.dirtyFiles + (activeFile to autoRes.updatedCode),
                            ambiguousImports = autoRes.ambiguousSymbols,
                            statusBannerMessage = "Imports ajoutés (${autoRes.addedImports.size}) ; « ${action.symbolName} » non trouvé."
                        )
                    }
                    autoRes.ambiguousSymbols.isNotEmpty()
                } else {
                    _uiState.update {
                        it.copy(
                            statusBannerMessage = "Aucun import trouvé pour « ${action.symbolName} » (vérifiez libs.versions.toml / Sync Gradle)."
                        )
                    }
                    false
                }
            }
            CursorImportAction.NoIdentifierAtCursor -> {
                runAutoImportAndOptimizeNow()
                _uiState.value.ambiguousImports.isNotEmpty()
            }
        }
    }

    /**
     * Triggered by Ctrl + Alt + O: cleans unused imports and sorts remaining imports alphabetically.
     */
    fun optimizeImportsOnly() {
        val state = _uiState.value
        val activeFile = state.activeFilePath ?: return
        if (!activeFile.endsWith(".kt")) return
        val optimized = autoImportEngine.optimizeImports(state.activeEditorCode)
        _uiState.update {
            it.copy(
                activeEditorCode = optimized,
                dirtyFiles = it.dirtyFiles + (activeFile to optimized),
                statusBannerMessage = "Imports optimisés et triés."
            )
        }
    }

    /**
     * Synchronizes all libraries declared in libs.versions.toml & build.gradle.kts:
     * 1. Parses declared coordinates locally & resolves bundled bytecode catalog + local JAR/AARs.
     * 2. Queries the Linux VM Daemon (/api/sync) to resolve/download & bytecode-index any external library.
     */
    fun syncGradleDependencies() {
        val project = _uiState.value.activeProject ?: return
        saveDirtyFilesSync()
        val allTextFiles = repository.readAllProjectTextFiles(project.id)
        reindexProject(project.id)

        _uiState.update {
            it.copy(
                declaredLibraries = autoImportEngine.getDeclaredLibraries(),
                indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                statusBannerMessage = "Synchronisation Gradle (libs.versions.toml & build.gradle.kts)..."
            )
        }

        viewModelScope.launch {
            val remoteSymbols = runCatching {
                daemonGateway.syncGradleDependencies(
                    config = resolveEffectiveDaemonConfig(project),
                    dirtyFiles = allTextFiles.filterKeys {
                        it.endsWith(".toml") || it.endsWith(".gradle.kts") || it.endsWith(".gradle")
                    }
                )
            }.getOrDefault(emptyList())

            if (remoteSymbols.isNotEmpty()) {
                withContext(ioDispatcher) {
                    repository.saveSyncedExternalSymbols(project.id, remoteSymbols)
                }
            }
            reindexProject(project.id, externalSymbols = remoteSymbols)
            val libCount = autoImportEngine.getDeclaredLibraries().size
            val symCount = autoImportEngine.getIndexedSymbols().size
            _uiState.update {
                it.copy(
                    declaredLibraries = autoImportEngine.getDeclaredLibraries(),
                    indexedSymbolCount = symCount,
                    statusBannerMessage = "Sync Gradle terminé : $libCount bibliothèque(s), $symCount symboles indexés."
                )
            }
        }
    }

    fun runAutoImportAndOptimizeNow() {
        val state = _uiState.value
        val project = state.activeProject ?: return
        val activeFile = state.activeFilePath ?: return
        if (!activeFile.endsWith(".kt")) return

        reindexProject(project.id, activeFile, state.activeEditorCode)
        val autoRes = autoImportEngine.applyUnambiguousAutoImports(state.activeEditorCode)
        val optimized = autoImportEngine.optimizeImports(autoRes.updatedCode)

        val msg = when {
            autoRes.addedImports.isNotEmpty() ->
                "Imports ajoutés (${autoRes.addedImports.size}) et triés."
            autoRes.ambiguousSymbols.isNotEmpty() ->
                "${autoRes.ambiguousSymbols.size} import(s) ambigu(s) à choisir."
            else -> "Imports vérifiés et optimisés."
        }

        _uiState.update {
            it.copy(
                activeEditorCode = optimized,
                dirtyFiles = it.dirtyFiles + (activeFile to optimized),
                ambiguousImports = autoRes.ambiguousSymbols,
                statusBannerMessage = msg
            )
        }
    }

    fun insertComposeSnippet(snippet: String) {
        val state = _uiState.value
        val activeFile = state.activeFilePath ?: return
        val merged = if (state.activeEditorCode.endsWith("\n") || state.activeEditorCode.isEmpty()) {
            state.activeEditorCode + snippet + "\n"
        } else {
            state.activeEditorCode + "\n\n" + snippet + "\n"
        }
        _uiState.update {
            it.copy(
                activeEditorCode = merged,
                dirtyFiles = it.dirtyFiles + (activeFile to merged)
            )
        }
        runAutoImportAndOptimizeNow()
    }

    fun createNewFile(relativePath: String, isComposableTemplate: Boolean) {
        val project = _uiState.value.activeProject ?: return
        val cleanRel = relativePath.trim().trimStart('/')
        if (cleanRel.isBlank()) return
        val finalPath = if (cleanRel.contains('.')) cleanRel else "$cleanRel.kt"
        val className = finalPath.substringAfterLast('/').substringBeforeLast('.').ifBlank { "NewComponent" }
        val inferredPkg = inferPackageFromPath(finalPath)

        val content = if (finalPath.endsWith(".kt") && isComposableTemplate) {
            """
            package $inferredPkg

            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.tooling.preview.Preview
            import androidx.compose.ui.unit.dp

            @Preview
            @Composable
            fun $className(modifier: Modifier = Modifier) {
                Column(modifier = modifier.padding(16.dp)) {
                    Text(
                        text = "$className",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }
            """.trimIndent() + "\n"
        } else if (finalPath.endsWith(".kt")) {
            """
            package $inferredPkg

            data class $className(
                val id: String,
                val label: String
            )
            """.trimIndent() + "\n"
        } else {
            ""
        }

        repository.writeFile(project.id, finalPath, content)
        val refreshedFiles = repository.listFiles(project.id)
        reindexProject(project.id)
        _uiState.update {
            it.copy(
                files = refreshedFiles,
                indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                statusBannerMessage = "Fichier créé : $finalPath"
            )
        }
        openFile(finalPath)
    }

    fun deleteFile(relativePath: String) {
        val project = _uiState.value.activeProject ?: return
        if (openTabsContains(relativePath)) {
            closeTab(relativePath)
        }
        repository.deleteFile(project.id, relativePath)
        val refreshed = repository.listFiles(project.id)
        reindexProject(project.id)
        _uiState.update {
            it.copy(
                files = refreshed,
                selectedFilePaths = it.selectedFilePaths - relativePath,
                indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                statusBannerMessage = "Fichier supprimé : $relativePath"
            )
        }
    }

    fun saveDirtyFilesSync() {
        val state = _uiState.value
        val project = state.activeProject ?: return
        for ((relPath, content) in state.dirtyFiles) {
            repository.writeFile(project.id, relPath, content)
        }
        if (state.dirtyFiles.isNotEmpty()) {
            reindexProject(project.id)
            _uiState.update {
                it.copy(
                    files = repository.listFiles(project.id),
                    dirtyFiles = emptyMap(),
                    indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                    statusBannerMessage = "Fichiers enregistrés."
                )
            }
        }
    }

    fun updateDaemonConfig(config: DaemonPairingConfig) {
        repository.saveDaemonConfig(config)
        _uiState.update {
            it.copy(
                daemonConfig = repository.loadDaemonConfig(),
                statusBannerMessage = "Configuration du démon Linux VM enregistrée."
            )
        }
        refreshDaemonConnection()
    }

    private fun resolveEffectiveDaemonConfig(project: WorkspaceProject?): DaemonPairingConfig {
        val base = _uiState.value.daemonConfig
        val localUrl = base.url.takeIf {
            it.startsWith("http://127.0.0.1") || it.startsWith("http://localhost")
        } ?: "http://127.0.0.1:8443"
        val relPath = if (project != null) {
            val vmFolder = DaemonCommandBuilder.resolveProjectVmFolder(project)
            if (vmFolder.startsWith("/mnt/shared/Documents/")) {
                vmFolder.removePrefix("/mnt/shared/Documents/").trim('/')
            } else {
                project.name
            }
        } else {
            base.remoteProjectRelPath.ifBlank { "." }
        }
        return DaemonPairingConfig(
            url = localUrl,
            certSha256 = "",
            authToken = "",
            remoteProjectRelPath = relPath.ifBlank { "." }
        )
    }

    fun refreshDaemonConnection() {
        val activeProj = _uiState.value.activeProject
        val config = resolveEffectiveDaemonConfig(activeProj)
        viewModelScope.launch {
            val status = daemonGateway.checkHealth(config)
            // Update daemonStatus immediately so UI shows connected in <50ms without waiting on indexing
            _uiState.update {
                it.copy(
                    daemonConfig = config,
                    daemonStatus = status
                )
            }
            if (status.connected && activeProj != null && config.remoteProjectRelPath != ".") {
                val remoteSymbols = runCatching {
                    daemonGateway.fetchRemoteIndex(config)
                }.getOrDefault(emptyList())
                if (remoteSymbols.isNotEmpty()) {
                    reindexProject(activeProj.id, externalSymbols = remoteSymbols)
                    _uiState.update {
                        it.copy(indexedSymbolCount = autoImportEngine.getIndexedSymbols().size)
                    }
                }
            }
        }
    }

    fun openDaemonPairingPanel() {
        _uiState.update {
            it.copy(
                activeSection = StudioSection.DAEMON,
                inspectorTab = InspectorTab.BUILD_DEPLOY
            )
        }
    }

    fun updateGitHubSettings(
        repoUrl: String,
        ownerLogin: String = "jfauchon94-lgtm",
        branch: String = "main",
        token: String = ""
    ) {
        val cleanUrl = repoUrl.trim().ifBlank { "https://github.com/jfauchon94-lgtm/test" }
        val cleanOwner = ownerLogin.trim().ifBlank { "jfauchon94-lgtm" }
        val cleanBranch = branch.trim().ifBlank { "main" }
        val cleanToken = token.trim()
        repository.saveUiPreference("github_repo_url", cleanUrl)
        repository.saveUiPreference("github_owner_login", cleanOwner)
        repository.saveUiPreference("github_branch", cleanBranch)
        repository.saveUiPreference("github_token", cleanToken)
        _uiState.update {
            it.copy(
                gitHubRepoUrl = cleanUrl,
                gitHubOwnerLogin = cleanOwner,
                gitHubBranch = cleanBranch,
                gitHubToken = cleanToken
            )
        }
    }

    fun pushToGitHub(
        repoUrl: String,
        branch: String = "main",
        commitMessage: String = "",
        githubToken: String = "",
        createNewRepo: Boolean = false,
        newRepoName: String = "",
        ownerLogin: String = "jfauchon94-lgtm",
        isPrivate: Boolean = false
    ) {
        val state = _uiState.value
        val project = state.activeProject ?: return
        updateGitHubSettings(
            repoUrl = repoUrl,
            ownerLogin = ownerLogin,
            branch = branch,
            token = githubToken
        )
        val dirtySnapshot = _uiState.value.dirtyFiles
        saveDirtyFilesSync()
        val filesToSend = if (!project.safTreeUri.isNullOrBlank()) {
            dirtySnapshot
        } else {
            repository.readAllProjectTextFiles(project.id)
        }

        _uiState.update {
            it.copy(
                isPushingToGitHub = true,
                inspectorTab = InspectorTab.BUILD_DEPLOY,
                statusBannerMessage = "Envoi du code sur GitHub..."
            )
        }

        viewModelScope.launch {
            val effectiveConfig = resolveEffectiveDaemonConfig(project)
            val result = daemonGateway.pushToGitHub(
                config = effectiveConfig,
                repoUrl = repoUrl.trim().ifBlank { "https://github.com/jfauchon94-lgtm/test" },
                branch = branch.trim().ifBlank { "main" },
                commitMessage = commitMessage.trim(),
                githubToken = githubToken.trim(),
                createNewRepo = createNewRepo,
                newRepoName = newRepoName.trim(),
                ownerLogin = ownerLogin.trim().ifBlank { "jfauchon94-lgtm" },
                isPrivate = isPrivate,
                dirtyFiles = filesToSend
            )
            val resolvedRepoUrl = if (result.success && result.repoUrl.isNotBlank()) {
                repository.saveUiPreference("github_repo_url", result.repoUrl)
                result.repoUrl
            } else {
                _uiState.value.gitHubRepoUrl
            }
            val pushBuildRecord = BuildRunRecord(
                projectName = project.name,
                taskName = "github:push",
                success = result.success,
                durationMs = result.durationMs,
                timestampMs = System.currentTimeMillis(),
                logOutput = buildString {
                    appendLine(result.message)
                    if (result.log.isNotBlank()) {
                        appendLine()
                        append(result.log)
                    }
                }.trim(),
                diagnostics = result.diagnostics
            )
            _uiState.update {
                it.copy(
                    isPushingToGitHub = false,
                    gitHubRepoUrl = resolvedRepoUrl,
                    lastGitHubResult = result,
                    latestBuild = pushBuildRecord,
                    buildHistory = (listOf(pushBuildRecord) + it.buildHistory).take(20),
                    inspectorTab = InspectorTab.BUILD_DEPLOY,
                    statusBannerMessage = result.message
                )
            }
        }
    }

    fun submitAntigravityPrompt(prompt: String) {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) return
        val state = _uiState.value
        val project = state.activeProject ?: return
        val activeFile = state.activeFilePath.orEmpty()
        val activeCode = state.activeEditorCode
        if (activeFile.isNotBlank() && state.dirtyFiles.containsKey(activeFile)) {
            repository.writeFile(project.id, activeFile, activeCode)
        }

        _uiState.update {
            it.copy(
                isRunningAiPrompt = true,
                statusBannerMessage = "Google Antigravity CLI traite votre demande..."
            )
        }

        viewModelScope.launch {
            val effectiveConfig = resolveEffectiveDaemonConfig(project)
            val res = daemonGateway.requestAiPrompt(
                config = effectiveConfig,
                prompt = cleanPrompt,
                activeFilePath = activeFile,
                activeCode = activeCode
            )
            if (res.success) {
                val refreshedFiles = repository.listFiles(project.id)
                val nextCode = res.updatedActiveCode ?: activeCode
                if (res.updatedActiveCode != null && activeFile.isNotBlank()) {
                    repository.writeFile(project.id, activeFile, res.updatedActiveCode)
                }
                reindexProject(
                    project.id,
                    activeOverridePath = if (activeFile.isNotBlank()) activeFile else null,
                    activeOverrideCode = if (activeFile.isNotBlank()) nextCode else null
                )
                _uiState.update {
                    it.copy(
                        isRunningAiPrompt = false,
                        files = refreshedFiles,
                        activeEditorCode = if (res.updatedActiveCode != null) nextCode else it.activeEditorCode,
                        dirtyFiles = it.dirtyFiles - res.modifiedFiles.toSet(),
                        indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                        statusBannerMessage = res.message
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isRunningAiPrompt = false,
                        statusBannerMessage = res.message
                    )
                }
            }
        }
    }

    fun runBuildAndDeploy(taskName: String = "assembleDebug") {
        val state = _uiState.value
        val project = state.activeProject ?: return
        // Ensure all unambiguous & delegate imports (e.g. getValue/setValue for `by remember`) are present before compiling
        if (state.autoImportOnTheFly && state.activeFilePath?.endsWith(".kt") == true) {
            val activePath = state.activeFilePath
            val autoRes = autoImportEngine.applyUnambiguousAutoImports(state.activeEditorCode)
            if (autoRes.addedImports.isNotEmpty()) {
                _uiState.update {
                    it.copy(
                        activeEditorCode = autoRes.updatedCode,
                        dirtyFiles = it.dirtyFiles + (activePath to autoRes.updatedCode),
                        ambiguousImports = autoRes.ambiguousSymbols
                    )
                }
            }
        }
        val dirtySnapshot = _uiState.value.dirtyFiles
        saveDirtyFilesSync()
        val filesToSend = if (!project.safTreeUri.isNullOrBlank()) {
            // SAF projects live on shared storage; only send dirty edits
            dirtySnapshot
        } else {
            repository.readAllProjectTextFiles(project.id)
        }

        _uiState.update {
            it.copy(
                isBuilding = true,
                inspectorTab = InspectorTab.BUILD_DEPLOY,
                statusBannerMessage = "Exécution de $taskName..."
            )
        }

        viewModelScope.launch {
            val effectiveConfig = resolveEffectiveDaemonConfig(project)
            val record = daemonGateway.triggerBuild(
                config = effectiveConfig,
                taskName = taskName,
                dirtyFiles = filesToSend
            ).copy(projectName = project.name)

            repository.recordBuildRun(record)
            val updatedHistory = repository.getBuildHistory(project.name)

            var deployDetails = ""
            if (taskName == "assembleDebug" && record.success && record.apk != null) {
                val currentState = _uiState.value
                val mode = currentState.deployTargetMode
                val deployGoogleBook = mode == DeployTargetMode.GOOGLEBOOK_ONLY || mode == DeployTargetMode.BOTH
                val deployPhysical = mode == DeployTargetMode.PHYSICAL_DEVICE_ONLY || mode == DeployTargetMode.BOTH
                val parts = mutableListOf<String>()

                if (deployGoogleBook) {
                    val appId = repository.detectProjectApplicationId(project.id)
                    val localOutcome = repository.localDeployer.installAndLaunchApk(
                        apkFile = File(record.apk.localPath),
                        targetPackageId = appId
                    ) { asyncMsg ->
                        _uiState.update { it.copy(statusBannerMessage = asyncMsg) }
                    }
                    if (localOutcome.started) parts.add(localOutcome.message)
                }

                val deviceSerial = currentState.selectedDeviceSerial
                    ?: currentState.connectedDevices.firstOrNull { it.isOnline }?.serial
                val shouldDeployRemote = deployPhysical && (!deviceSerial.isNullOrBlank() || currentState.daemonStatus.connected)
                if (shouldDeployRemote) {
                    val hr = runCatching {
                        daemonGateway.triggerHotReload(
                            config = effectiveConfig,
                            deviceSerial = deviceSerial ?: "auto",
                            dirtyFiles = emptyMap()
                        )
                    }.getOrNull()
                    if (hr != null && hr.success && hr.deviceSerial.isNotBlank()) {
                        parts.add("Lancé sur ${hr.deviceSerial} (${hr.transport.name})")
                    }
                }
                if (parts.isNotEmpty()) {
                    deployDetails = " · " + parts.joinToString(" · ")
                }
            }

            val summary = if (record.success) {
                if (record.apk != null) {
                    "APK prêt (${record.apk.fileName})$deployDetails"
                } else if (taskName == "assembleDebug") {
                    val detail = record.logOutput.lines()
                        .firstOrNull { it.contains("injoignable") }
                        ?.removePrefix("> Info : ")
                    detail ?: "Démon Linux VM non connecté : vérification syntaxique uniquement (aucun APK compilé). Lancez start_daemon.sh dans le Terminal."
                } else {
                    "Vérification terminée avec succès (${record.durationMs} ms)."
                }
            } else {
                val firstErr = record.diagnostics.firstOrNull()?.message
                    ?: record.logOutput.lines().lastOrNull { it.isNotBlank() }?.take(140)
                if (!firstErr.isNullOrBlank()) {
                    "Échec : $firstErr"
                } else {
                    "Échec de compilation (${record.diagnostics.size} diagnostic(s))."
                }
            }

            val usedLiveDaemon = !record.logOutput.startsWith("> Vérification statique locale")
            _uiState.update {
                it.copy(
                    isBuilding = false,
                    latestBuild = record,
                    buildHistory = updatedHistory,
                    daemonStatus = if (usedLiveDaemon && !it.daemonStatus.connected) {
                        it.daemonStatus.copy(
                            connected = true,
                            transportLabel = "Connexion locale automatique (${effectiveConfig.url})",
                            detailMessage = "Démon Linux VM connecté automatiquement"
                        )
                    } else {
                        it.daemonStatus
                    },
                    statusBannerMessage = summary
                )
            }
        }
    }

    fun jumpToDiagnostic(diagnostic: BuildDiagnostic) {
        val files = _uiState.value.files
        val matched = files.firstOrNull {
            it.relativePath == diagnostic.file ||
                diagnostic.file.endsWith(it.relativePath) ||
                it.relativePath.endsWith(diagnostic.file.substringAfterLast('/'))
        } ?: return
        openFile(matched.relativePath, lineToJump = diagnostic.line)
    }

    private fun resolveTargetFileForDiagnostics(diagnostics: List<BuildDiagnostic>): String? {
        val state = _uiState.value
        val firstDiagFile = diagnostics.firstOrNull()?.file
        if (!firstDiagFile.isNullOrBlank() && firstDiagFile != "git/github") {
            val matched = state.files.firstOrNull {
                it.relativePath == firstDiagFile ||
                    firstDiagFile.endsWith(it.relativePath) ||
                    it.relativePath.endsWith(firstDiagFile.substringAfterLast('/'))
            }
            if (matched != null) return matched.relativePath
        }
        return state.activeFilePath
    }

    fun applyQuickFixForDiagnostics(diagnosticsOverride: List<BuildDiagnostic>? = null) {
        val state = _uiState.value
        val project = state.activeProject ?: return
        val diagnostics = diagnosticsOverride
            ?: state.lastHotReloadResult?.diagnostics?.takeIf { it.isNotEmpty() }
            ?: state.latestBuild?.diagnostics.orEmpty()
        if (diagnostics.isEmpty()) return

        val targetPath = resolveTargetFileForDiagnostics(diagnostics) ?: return
        if (state.activeFilePath != targetPath) {
            openFile(targetPath)
        }
        val currentCode = if (_uiState.value.activeFilePath == targetPath) {
            _uiState.value.activeEditorCode
        } else {
            repository.readFile(project.id, targetPath)
        }
        val fileDiagnostics = diagnostics.filter { d ->
            targetPath.endsWith(d.file.substringAfterLast('/')) || d.file.isBlank()
        }.ifEmpty { diagnostics }

        val res = KotlinQuickFixEngine.applyQuickFixes(
            code = currentCode,
            diagnostics = fileDiagnostics,
            autoImportEngine = autoImportEngine
        )
        if (res.appliedFixesCount > 0 && res.fixedCode != currentCode) {
            repository.writeFile(project.id, targetPath, res.fixedCode)
            reindexProject(project.id, activeOverridePath = targetPath, activeOverrideCode = res.fixedCode)
            _uiState.update {
                it.copy(
                    activeFilePath = targetPath,
                    activeEditorCode = res.fixedCode,
                    dirtyFiles = it.dirtyFiles - targetPath,
                    indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                    statusBannerMessage = "Quick Fix appliqué (${res.appliedFixesCount}) : ${res.summary}"
                )
            }
        } else {
            _uiState.update { it.copy(statusBannerMessage = res.summary) }
        }
    }

    fun fixDiagnosticsWithGemini(diagnosticsOverride: List<BuildDiagnostic>? = null) {
        val state = _uiState.value
        val project = state.activeProject ?: return
        val diagnostics = diagnosticsOverride
            ?: state.lastHotReloadResult?.diagnostics?.takeIf { it.isNotEmpty() }
            ?: state.latestBuild?.diagnostics.orEmpty()
        val buildLog = state.latestBuild?.logOutput.orEmpty()
        if (diagnostics.isEmpty() && state.latestBuild?.success != false && state.lastHotReloadResult?.success != false) {
            _uiState.update { it.copy(statusBannerMessage = "Aucune erreur de compilation à corriger.") }
            return
        }

        val targetPath = resolveTargetFileForDiagnostics(diagnostics) ?: return
        if (state.activeFilePath != targetPath) {
            openFile(targetPath)
        }
        val currentCode = if (_uiState.value.activeFilePath == targetPath) {
            _uiState.value.activeEditorCode
        } else {
            repository.readFile(project.id, targetPath)
        }
        val fileDiagnostics = diagnostics.filter { d ->
            targetPath.endsWith(d.file.substringAfterLast('/')) || d.file.isBlank()
        }.ifEmpty { diagnostics }

        _uiState.update {
            it.copy(
                isFixingWithGemini = true,
                statusBannerMessage = "Envoi du code et des erreurs à Google Antigravity CLI..."
            )
        }

        viewModelScope.launch {
            val effectiveConfig = resolveEffectiveDaemonConfig(project)
            val aiRes = daemonGateway.requestAiFix(
                config = effectiveConfig,
                filePath = targetPath,
                code = currentCode,
                diagnostics = fileDiagnostics,
                buildLog = buildLog
            )

            if (aiRes.success && !aiRes.fixedCode.isNullOrBlank()) {
                repository.writeFile(project.id, targetPath, aiRes.fixedCode)
                reindexProject(project.id, activeOverridePath = targetPath, activeOverrideCode = aiRes.fixedCode)
                _uiState.update {
                    it.copy(
                        isFixingWithGemini = false,
                        activeFilePath = targetPath,
                        activeEditorCode = aiRes.fixedCode,
                        dirtyFiles = it.dirtyFiles - targetPath,
                        indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                        statusBannerMessage = aiRes.message
                    )
                }
            } else {
                // Never auto-open the Android Share Sheet! Apply deterministic Quick Fix if helpful and report the exact Gemini CLI message.
                val qf = if (fileDiagnostics.isNotEmpty()) {
                    KotlinQuickFixEngine.applyQuickFixes(
                        code = currentCode,
                        diagnostics = fileDiagnostics,
                        autoImportEngine = autoImportEngine
                    )
                } else null

                if (qf != null && qf.appliedFixesCount > 0 && qf.fixedCode != currentCode) {
                    repository.writeFile(project.id, targetPath, qf.fixedCode)
                    reindexProject(project.id, activeOverridePath = targetPath, activeOverrideCode = qf.fixedCode)
                    _uiState.update {
                        it.copy(
                            isFixingWithGemini = false,
                            activeFilePath = targetPath,
                            activeEditorCode = qf.fixedCode,
                            dirtyFiles = it.dirtyFiles - targetPath,
                            indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                            statusBannerMessage = "Quick Fix appliqué (${qf.appliedFixesCount}) · Antigravity CLI : ${aiRes.message}"
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isFixingWithGemini = false,
                            statusBannerMessage = aiRes.message
                        )
                    }
                }
            }
        }
    }

    fun consumePendingGeminiSharePrompt() {
        _uiState.update { it.copy(pendingGeminiSharePrompt = null) }
    }

    fun applyFixedCodeFromClipboard(clipboardText: String) {
        val state = _uiState.value
        val project = state.activeProject ?: return
        val targetPath = state.activeFilePath ?: return
        val extracted = KotlinQuickFixEngine.extractKotlinCodeFromMarkdown(clipboardText)
        if (extracted.isNullOrBlank()) {
            _uiState.update {
                it.copy(statusBannerMessage = "Aucun bloc de code Kotlin valide trouvé dans le presse-papier.")
            }
            return
        }
        repository.writeFile(project.id, targetPath, extracted)
        reindexProject(project.id, activeOverridePath = targetPath, activeOverrideCode = extracted)
        _uiState.update {
            it.copy(
                activeEditorCode = extracted,
                dirtyFiles = it.dirtyFiles - targetPath,
                indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                statusBannerMessage = "Correctif Gemini appliqué dans ${targetPath.substringAfterLast('/')}."
            )
        }
    }

    fun importSafFolder(treeUri: Uri) {
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching { repository.importSafProjectTree(treeUri) }
            }
            result.onSuccess { (project, discoveredPairing) ->
                val cfg = discoveredPairing ?: _uiState.value.daemonConfig
                loadProjectInternal(project, daemonConfig = cfg)
                val st = _uiState.value
                val ktCount = st.files.count { it.relativePath.endsWith(".kt") }
                val libCount = st.declaredLibraries.size
                val symCount = st.indexedSymbolCount
                _uiState.update {
                    it.copy(
                        statusBannerMessage = buildString {
                            append("Dossier « ${project.name} » ouvert : $ktCount fichiers Kotlin, $libCount librairies, $symCount symboles indexés")
                            if (discoveredPairing != null) append(" (démon appairé)")
                        }
                    )
                }
                if (discoveredPairing != null) {
                    refreshDaemonConnection()
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(statusBannerMessage = "Erreur SAF : ${err.message}")
                }
            }
        }
    }

    /**
     * Strict 4-point contract inbound Drag-and-Drop handler:
     * 1. Requests DragAndDropPermissions synchronously on Main thread BEFORE launching coroutine.
     * 2. Copies all bytes on Dispatchers.IO into app-owned filesDir and closes stream.
     * 3. Releases permission ONLY in finally after copy completes.
     * 4. Handles internal batch drags across folders and foreign content:// or text drops.
     */
    fun handleInboundDrop(
        activity: Activity?,
        context: Context,
        androidDragEvent: DragEvent,
        targetFolder: String
    ): Boolean {
        val project = _uiState.value.activeProject ?: return false
        val clipData: ClipData = androidDragEvent.clipData ?: return false
        if (clipData.itemCount == 0) return false

        // Check if this is an internal project batch move/copy gesture via localState
        val internalPaths = (androidDragEvent.localState as? List<*>)
            ?.filterIsInstance<String>()
            .orEmpty()
        if (internalPaths.isNotEmpty()) {
            var movedCount = 0
            for (srcRel in internalPaths) {
                val srcFolder = srcRel.substringBeforeLast('/', "")
                if (srcFolder == targetFolder.trim('/')) continue // Ignore no-op self-drop
                runCatching {
                    repository.copyOrMoveFile(project.id, srcRel, targetFolder, move = false)
                    movedCount++
                }
            }
            if (movedCount == 0) return false
            val refreshed = repository.listFiles(project.id)
            reindexProject(project.id)
            _uiState.update {
                it.copy(
                    files = refreshed,
                    indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                    statusBannerMessage = "$movedCount fichier(s) copié(s) vers ${targetFolder.ifBlank { "racine" }}."
                )
            }
            return true
        }

        // Step (a): Synchronously acquire DragAndDropPermissions on Main thread BEFORE coroutine!
        val dragPermission = runCatching {
            activity?.requestDragAndDropPermissions(androidDragEvent)
        }.getOrNull()

        data class PendingDropItem(val uri: Uri?, val text: CharSequence?, val index: Int)
        val items = (0 until clipData.itemCount).map { i ->
            val item = clipData.getItemAt(i)
            PendingDropItem(item.uri, item.text, i)
        }

        viewModelScope.launch {
            try {
                val importedEntries = withContext(ioDispatcher) {
                    val imported = mutableListOf<ProjectFileEntry>()
                    for (pending in items) {
                        if (pending.uri != null) {
                            val uri = pending.uri
                            val fileName = resolveDisplayName(context, uri)
                                ?: uri.lastPathSegment?.substringAfterLast('/')
                                ?: "DroppedFile_${pending.index + 1}.kt"
                            val stream = context.contentResolver.openInputStream(uri)
                                ?: throw IllegalStateException("Flux introuvable pour $uri")
                            val entry = repository.importStreamIntoProject(
                                projectId = project.id,
                                targetFolder = targetFolder,
                                displayName = fileName,
                                input = stream,
                                expectedMinNonEmpty = true
                            )
                            imported.add(entry)
                        } else if (!pending.text.isNullOrBlank()) {
                            val bytes = pending.text.toString().toByteArray(Charsets.UTF_8)
                            val entry = repository.importStreamIntoProject(
                                projectId = project.id,
                                targetFolder = targetFolder,
                                displayName = "Snippet_${System.currentTimeMillis()}_${pending.index + 1}.kt",
                                input = ByteArrayInputStream(bytes),
                                expectedMinNonEmpty = true
                            )
                            imported.add(entry)
                        }
                    }
                    imported
                }

                if (importedEntries.isNotEmpty()) {
                    val refreshed = repository.listFiles(project.id)
                    reindexProject(project.id)
                    _uiState.update {
                        it.copy(
                            files = refreshed,
                            indexedSymbolCount = autoImportEngine.getIndexedSymbols().size,
                            statusBannerMessage = "${importedEntries.size} élément(s) importé(s) par glisser-déposer."
                        )
                    }
                    openFile(importedEntries.first().relativePath)
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusBannerMessage = "Échec du dépôt : ${e.message}")
                }
            } finally {
                // Step (c): Release permission ONLY in finally after IO copy completes
                runCatching { dragPermission?.release() }
            }
        }
        return true
    }

    fun printActiveFile(activityContext: Context): Boolean {
        val state = _uiState.value
        val activePath = state.activeFilePath ?: return false
        val ok = repository.printFile(
            activityContext = activityContext,
            fileName = activePath.substringAfterLast('/'),
            content = state.activeEditorCode
        )
        if (ok) {
            _uiState.update { it.copy(statusBannerMessage = "Impression PDF lancée pour $activePath.") }
        }
        return ok
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusBannerMessage = null) }
    }

    fun filteredFiles(state: StudioUiState = _uiState.value): List<ProjectFileEntry> {
        return state.files.filter { entry ->
            val matchesSearch = state.searchQuery.isBlank() ||
                entry.relativePath.contains(state.searchQuery, ignoreCase = true)
            val matchesFilter = when (state.fileFilter) {
                FileFilterChip.ALL -> true
                FileFilterChip.KOTLIN -> entry.relativePath.endsWith(".kt")
                FileFilterChip.COMPOSE -> entry.relativePath.endsWith(".kt") &&
                    (entry.relativePath.contains("/ui/") ||
                        entry.fileName.contains("Screen") ||
                        entry.fileName.contains("Board") ||
                        entry.fileName.contains("Badge") ||
                        entry.fileName.contains("Card"))
                FileFilterChip.GRADLE -> entry.relativePath.endsWith(".kts") ||
                    entry.relativePath.endsWith(".toml") ||
                    entry.relativePath.endsWith(".xml")
            }
            matchesSearch && matchesFilter
        }
    }

    private fun openTabsContains(path: String): Boolean = _uiState.value.openTabs.contains(path)

    private fun reindexProject(
        projectId: String,
        activeOverridePath: String? = null,
        activeOverrideCode: String? = null,
        externalSymbols: List<SymbolEntry> = emptyList()
    ) {
        val allText = repository.readAllProjectTextFiles(projectId).toMutableMap()
        if (activeOverridePath != null && activeOverrideCode != null) {
            allText[activeOverridePath] = activeOverrideCode
        }
        for ((dirtyPath, dirtyCode) in _uiState.value.dirtyFiles) {
            if (dirtyPath != activeOverridePath) {
                allText[dirtyPath] = dirtyCode
            }
        }
        val kotlinFiles = allText.filterKeys { it.endsWith(".kt") }
        val gradleFiles = allText.filterKeys {
            it.endsWith(".kts") || it.endsWith(".gradle") || it.endsWith(".toml")
        }
        val parsedDeps = GradleDependencyParser.parseProjectDependencies(gradleFiles)
        val downloadedMavenSyms = repository.mavenLibraryManager.loadAllDownloadedSymbolsForLibraries(
            parsedDeps.map { it.coordinateKey }.toSet()
        )
        val localArchiveSyms = repository.scanLocalProjectArchives(projectId) + downloadedMavenSyms
        autoImportEngine.indexProjectFiles(
            kotlinFiles = kotlinFiles,
            gradleFiles = gradleFiles,
            externalSymbols = externalSymbols,
            catalogProvider = repository.libraryCatalog,
            localArchiveSymbols = localArchiveSyms
        )
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameCol = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameCol >= 0 && cursor.moveToFirst()) cursor.getString(nameCol) else null
            }
        }.getOrNull()
    }

    private fun extractIdentifierPrefixBeforeCursor(code: String, cursorOffset: Int): String {
        val safeEnd = cursorOffset.coerceIn(0, code.length)
        var start = safeEnd
        while (start > 0) {
            val ch = code[start - 1]
            if (ch.isLetterOrDigit() || ch == '_' || ch == '@') {
                start--
            } else {
                break
            }
        }
        return code.substring(start, safeEnd)
    }

    private fun extractPackageLine(code: String): String {
        val line = code.lines().firstOrNull { it.trim().startsWith("package ") } ?: return ""
        return line.trim().removePrefix("package ").trim()
    }

    private fun inferPackageFromPath(relPath: String): String {
        val normalized = relPath.replace('\\', '/')
        val marker = listOf("/java/", "/kotlin/").firstOrNull { normalized.contains(it) }
        val afterMarker = if (marker != null) {
            normalized.substringAfter(marker)
        } else {
            normalized
        }
        val folder = afterMarker.substringBeforeLast('/', "")
        return folder.replace('/', '.').trim('.').ifBlank { "com.studio.workspace" }
    }

    class Factory(
        private val repository: StudioWorkspaceRepository,
        private val daemonGateway: DaemonGateway,
        private val networkObserver: NetworkConnectivityObserver? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return StudioViewModel(repository, daemonGateway, networkObserver) as T
        }
    }
}
