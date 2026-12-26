package com.droid.smallstudio.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.LaptopChromebook
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.ViewCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowLayoutInfo
import com.droid.smallstudio.data.CompiledApkArtifact
import com.droid.smallstudio.data.DeployTargetMode
import com.droid.smallstudio.data.StudioWorkspaceRepository
import com.droid.smallstudio.ui.components.CodeEditorPane
import com.droid.smallstudio.ui.components.ImmediateEscContainer
import com.droid.smallstudio.ui.components.InspectorAndDaemonPane
import com.droid.smallstudio.ui.components.ProjectExplorerPane
import com.droid.smallstudio.ui.components.StudioTooltipIconButton
import com.droid.smallstudio.ui.components.desktopTouchTarget

val ExclusionRectCountKey = SemanticsPropertyKey<Int>("ExclusionRectCount")
var SemanticsPropertyReceiver.exclusionRectCount by ExclusionRectCountKey

@Composable
fun SmallStudioApp(
    viewModel: StudioViewModel,
    repository: StudioWorkspaceRepository,
    windowLayoutInfo: WindowLayoutInfo? = null,
    onRequestOpenSafFolder: () -> Unit = {},
    onRequestImportSafFile: () -> Unit = {},
    onRequestExportSnapshotSaf: () -> Unit = {},
    onRequestImportSnapshotSaf: () -> Unit = {},
    onRequestExportApkSaf: (CompiledApkArtifact) -> Unit = {},
    onOpenAdjacentWindow: (projectId: String, filePath: String) -> Unit = { _, _ -> },
    onToggleFullscreen: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val appContext = LocalContext.current

    LaunchedEffect(uiState.pendingGeminiSharePrompt) {
        val prompt = uiState.pendingGeminiSharePrompt ?: return@LaunchedEffect
        runCatching {
            val cm = appContext.getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("Prompt Gemini", prompt))
            val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_TEXT, prompt)
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(
                android.content.Intent.createChooser(sendIntent, "Corriger avec Gemini")
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        viewModel.consumePendingGeminiSharePrompt()
    }

    // Track whether ANY Compose text field currently owns focus (NEVER check window.currentFocus is EditText!)
    var activeTextFocusCount by remember { mutableStateOf(0) }
    val isTextInputFocused = activeTextFocusCount > 0
    val updateTextFocus: (Boolean) -> Unit = remember {
        { focused ->
            activeTextFocusCount = if (focused) {
                activeTextFocusCount + 1
            } else {
                (activeTextFocusCount - 1).coerceAtLeast(0)
            }
        }
    }

    // Transient dialog states & drafts stored in rememberSaveable so recreate() preserves everything!
    var showNewFileDialog by rememberSaveable { mutableStateOf(false) }
    var newFileNameDraft by rememberSaveable { mutableStateOf("app/src/main/java/com/noteflow/ui/FeatureCard.kt") }
    var newFileComposableDraft by rememberSaveable { mutableStateOf(true) }

    var showNewProjectDialog by rememberSaveable { mutableStateOf(false) }
    var newProjectNameDraft by rememberSaveable { mutableStateOf("GoogleBookComposeApp") }
    var newProjectCmpDraft by rememberSaveable { mutableStateOf(false) }

    var showShortcutsDialog by rememberSaveable { mutableStateOf(false) }
    var showGitHubDialog by rememberSaveable { mutableStateOf(false) }

    // Persisted / saveable pane width states (in dp)
    var leftExplorerWidthDp by rememberSaveable { mutableFloatStateOf(304f) }
    var rightInspectorWidthDp by rememberSaveable { mutableFloatStateOf(320f) }

    LaunchedEffect(uiState.statusBannerMessage) {
        val msg = uiState.statusBannerMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.dismissBanner()
        }
    }

    val halfOpenedFold = remember(windowLayoutInfo) {
        windowLayoutInfo?.displayFeatures
            ?.filterIsInstance<FoldingFeature>()
            ?.firstOrNull { it.state == FoldingFeature.State.HALF_OPENED }
    }

    val visibleFiles = remember(uiState.files, uiState.fileFilter, uiState.searchQuery) {
        viewModel.filteredFiles(uiState)
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxSize()
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    event.key == Key.F1 -> {
                        showShortcutsDialog = true
                        true
                    }
                    event.key == Key.F5 -> {
                        viewModel.runBuildAndDeploy("assembleDebug")
                        true
                    }
                    event.key == Key.F6 -> {
                        viewModel.syncGradleDependencies()
                        true
                    }
                    (event.isCtrlPressed || event.isMetaPressed) && event.key == Key.F10 -> {
                        viewModel.restartActivityNow()
                        true
                    }
                    event.key == Key.F10 -> {
                        viewModel.triggerHotReloadNow()
                        true
                    }
                    event.key == Key.F9 -> {
                        viewModel.runBuildAndDeploy("testDebugUnitTest")
                        true
                    }
                    (event.isCtrlPressed || event.isMetaPressed) && event.isAltPressed && event.key == Key.L -> {
                        viewModel.reformatActiveFileNow()
                        true
                    }
                    (event.isCtrlPressed || event.isMetaPressed) && event.isShiftPressed && !event.isAltPressed && event.key == Key.L -> {
                        viewModel.checkFormattingNow()
                        true
                    }
                    (event.isCtrlPressed || event.isMetaPressed) && !event.isAltPressed && event.key == Key.O -> {
                        onRequestOpenSafFolder()
                        true
                    }
                    !isTextInputFocused && event.key == Key.Tab -> {
                        focusManager.moveFocus(
                            if (event.isShiftPressed) FocusDirection.Previous else FocusDirection.Next
                        )
                        true
                    }
                    else -> false
                }
            }
            .testTag("studio_root_shell")
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val totalWidth = maxWidth
            val isCompact = totalWidth < 600.dp
            val isThreePaneDesktop = totalWidth >= 1360.dp

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(WindowInsets.navigationBars.asPaddingValues())
            ) {
                // Merged Desktop Caption Bar & Open File Tabs
                MergedCaptionTabBar(
                    windowWidth = totalWidth,
                    hasActiveProject = uiState.activeProject != null,
                    openTabs = uiState.openTabs,
                    activeFilePath = uiState.activeFilePath,
                    dirtyPaths = uiState.dirtyFiles.keys,
                    isBuilding = uiState.isBuilding,
                    isDaemonConnected = uiState.daemonStatus.connected,
                    deployTargetMode = uiState.deployTargetMode,
                    onSelectDeployTarget = viewModel::setDeployTargetMode,
                    onSelectTab = { path -> viewModel.openFile(path) },
                    onCloseTab = { path -> viewModel.closeTab(path) },
                    onRunDeploy = { viewModel.runBuildAndDeploy("assembleDebug") },
                    onApplyChanges = viewModel::triggerHotReloadNow,
                    onRestartActivity = viewModel::restartActivityNow,
                    onOpenGitHubPush = {
                        showGitHubDialog = true
                    },
                    isPushingToGitHub = uiState.isPushingToGitHub,
                    onOpenDaemonStatus = viewModel::openDaemonPairingPanel,
                    onAutoImportNow = viewModel::runAutoImportAndOptimizeNow,
                    onSaveAll = viewModel::saveDirtyFilesSync,
                    onOpenCurrentInAdjacentWindow = {
                        val projId = uiState.activeProject?.id ?: return@MergedCaptionTabBar
                        val file = uiState.activeFilePath ?: return@MergedCaptionTabBar
                        viewModel.saveDirtyFilesSync()
                        onOpenAdjacentWindow(projId, file)
                    },
                    onOpenProjectFolderSaf = onRequestOpenSafFolder,
                    onCloseProject = viewModel::closeActiveProject,
                    onImportFileSaf = onRequestImportSafFile,
                    onExportSnapshotSaf = onRequestExportSnapshotSaf,
                    onImportSnapshotSaf = onRequestImportSnapshotSaf,
                    onOpenShortcutsHelp = { showShortcutsDialog = true }
                )

                // Main Adaptive Body
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    if (uiState.activeProject == null) {
                        WelcomeStudioPane(
                            recentProjects = uiState.projects,
                            onNewProject = { showNewProjectDialog = true },
                            onOpenFolder = onRequestOpenSafFolder,
                            onImportSnapshot = onRequestImportSnapshotSaf,
                            onOpenRecent = viewModel::selectProject,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else if (halfOpenedFold != null && halfOpenedFold.orientation == FoldingFeature.Orientation.HORIZONTAL) {
                        // Foldable Tabletop Posture: Editor on Top, Build/Deploy Inspector on Bottom
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CodeEditorPane(
                                activeFilePath = uiState.activeFilePath,
                                code = uiState.activeEditorCode,
                                fontScale = uiState.editorFontScale,
                                autoImportOnTheFly = uiState.autoImportOnTheFly,
                                dockPosition = uiState.paletteDockPosition,
                                completionSuggestions = uiState.completionSuggestions,
                                ambiguousImports = uiState.ambiguousImports,
                                indexedSymbolCount = uiState.indexedSymbolCount,
                                declaredLibraryCount = uiState.declaredLibraries.size,
                                isComposeMultiplatform = uiState.isComposeMultiplatform,
                                jumpToLineRequest = uiState.jumpToLineRequest,
                                requestInitialEditorFocus = true,
                                onCodeChanged = viewModel::onEditorCodeChanged,
                                onApplyCompletion = viewModel::applyCompletionSuggestion,
                                onResolveAmbiguousImport = viewModel::resolveAmbiguousImport,
                                onTriggerAutoImportAndOptimize = viewModel::runAutoImportAndOptimizeNow,
                                onCheckImportAtCursor = viewModel::checkImportAtCursorOrFile,
                                onOptimizeImportsOnly = viewModel::optimizeImportsOnly,
                                formattingIssueCount = uiState.formattingDiagnostics.size,
                                onCheckFormattingNow = viewModel::checkFormattingNow,
                                onReformatCodeNow = viewModel::reformatActiveFileNow,
                                isRunningAiPrompt = uiState.isRunningAiPrompt,
                                onSubmitAiPrompt = viewModel::submitAntigravityPrompt,
                                onSyncGradleDependencies = viewModel::syncGradleDependencies,
onOpenLibrariesManager = viewModel::openLibrariesManager,
autoHotReloadEnabled = uiState.autoHotReloadEnabled,
isHotReloading = uiState.isHotReloading,
hotReloadCount = uiState.hotReloadCount,
onTriggerHotReload = viewModel::triggerHotReloadNow,
onRestartActivity = viewModel::restartActivityNow,
onToggleAutoHotReload = viewModel::setAutoHotReloadEnabled,
                                onToggleAutoImportOnTheFly = viewModel::setAutoImportOnTheFly,
                                onInsertSnippet = viewModel::insertComposeSnippet,
                                onCycleDockPosition = viewModel::setPaletteDockPosition,
                                onZoomFactor = viewModel::adjustEditorZoom,
                                onSaveAll = viewModel::saveDirtyFilesSync,
                                onPrintPdf = { act -> viewModel.printActiveFile(act) },
                                onToggleFullscreen = onToggleFullscreen,
                                onClearJumpToLine = viewModel::clearJumpToLineRequest,
                                onInboundDrop = { act, ev, folder ->
                                    viewModel.handleInboundDrop(act, act ?: repositoryContextFallback(act), ev, folder)
                                },
                                onTextInputFocusChanged = updateTextFocus,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )
                            InspectorAndDaemonPane(
                                selectedTab = uiState.inspectorTab,
                                activeFilePath = uiState.activeFilePath,
                                activeCode = uiState.activeEditorCode,
                                composablePreviews = uiState.composablePreviews,
                                declaredLibraries = uiState.declaredLibraries,
                                libraryPresets = uiState.libraryPresets,
                                downloadedCoordinates = uiState.downloadedCoordinates,
                                availableKmpTargets = uiState.availableKmpTargets,
                                selectedKmpTarget = uiState.selectedKmpTarget,
                                hasVersionCatalogFile = uiState.hasVersionCatalogFile,
                                useVersionCatalogWhenAvailable = uiState.useVersionCatalogWhenAvailable,
                                primaryBuildGradlePath = uiState.primaryBuildGradlePath,
                                isDownloadingLibrary = uiState.isDownloadingLibrary,
                                indexedSymbolCount = uiState.indexedSymbolCount,
                                isComposeMultiplatform = uiState.isComposeMultiplatform,
                                isBuilding = uiState.isBuilding,
                                latestBuild = uiState.latestBuild,
                                isNetworkOnline = uiState.isNetworkOnline,
                                daemonConfig = uiState.daemonConfig,
                                daemonStatus = uiState.daemonStatus,
                                activeProject = uiState.activeProject,
                                onSelectTab = viewModel::selectInspectorTab,
                                onRunBuildAndDeploy = viewModel::runBuildAndDeploy,
                                onSyncGradleDependencies = viewModel::syncGradleDependencies,
                                onSelectKmpTarget = viewModel::setSelectedKmpTarget,
                                onToggleUseVersionCatalog = viewModel::setUseVersionCatalogWhenAvailable,
                                onDownloadAndInstallLibrary = viewModel::downloadAndInstallLibrary,
                                onJumpToDiagnostic = viewModel::jumpToDiagnostic,
                                isFixingWithGemini = uiState.isFixingWithGemini,
                                onQuickFixDiagnostics = { viewModel.applyQuickFixForDiagnostics() },
                                onFixWithGemini = { viewModel.fixDiagnosticsWithGemini() },
                                onApplyClipboardFix = viewModel::applyFixedCodeFromClipboard,
                                onExportApkViaSaf = onRequestExportApkSaf,
                                onUpdateDaemonConfig = viewModel::updateDaemonConfig,
                                onRefreshDaemonStatus = viewModel::refreshDaemonConnection,
mavenSearchQuery = uiState.mavenSearchQuery,
mavenSearchResults = uiState.mavenSearchResults,
isSearchingMaven = uiState.isSearchingMaven,
onMavenSearchQueryChanged = viewModel::setMavenSearchQuery,
onSearchMaven = viewModel::searchMavenRepositories,
availableUpdates = uiState.availableUpdates,
isCheckingUpdates = uiState.isCheckingUpdates,
updatesCheckedOnce = uiState.updatesCheckedOnce,
onCheckUpdates = viewModel::checkDependencyUpdates,
onApplyUpdate = viewModel::applyDependencyUpdate,
connectedDevices = uiState.connectedDevices,
selectedDeviceSerial = uiState.selectedDeviceSerial,
autoHotReloadEnabled = uiState.autoHotReloadEnabled,
isHotReloading = uiState.isHotReloading,
hotReloadCount = uiState.hotReloadCount,
lastHotReloadResult = uiState.lastHotReloadResult,
onRefreshDevices = viewModel::refreshConnectedDevices,
onSelectDevice = viewModel::selectTargetDevice,
onPairWireless = viewModel::pairWirelessDevice,
onConnectWireless = viewModel::connectWirelessDevice,
onToggleAutoHotReload = viewModel::setAutoHotReloadEnabled,
onTriggerHotReload = viewModel::triggerHotReloadNow,
onRestartActivity = viewModel::restartActivityNow,
                                onTextInputFocusChanged = updateTextFocus,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )
                        }
                    } else if (isCompact) {
                        // < 600.dp: Single Active Pane + Bottom NavigationBar
                        val localCtx = androidx.compose.ui.platform.LocalContext.current
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            when (uiState.activeSection) {
                                StudioSection.PROJECT -> ProjectExplorerPane(
                                    projects = uiState.projects,
                                    activeProject = uiState.activeProject,
                                    files = visibleFiles,
                                    selectedPaths = uiState.selectedFilePaths,
                                    activeFilePath = uiState.activeFilePath,
                                    fileFilter = uiState.fileFilter,
                                    searchQuery = uiState.searchQuery,
                                    viewMode = uiState.explorerViewMode,
                                    requestWorkspaceFocus = true,
                                    resolvePhysicalFile = { rel ->
                                        uiState.activeProject?.let { repository.resolvePhysicalFile(it.id, rel) }
                                    },
                                    onSelectProject = viewModel::selectProject,
onCloseActiveProject = viewModel::closeActiveProject,
                                    onRequestNewProjectDialog = { showNewProjectDialog = true },
                                    onRequestNewFileDialog = { showNewFileDialog = true },
                                    onRequestOpenSafFolder = onRequestOpenSafFolder,
                                    onFilterSelected = viewModel::setFileFilter,
                                    onSearchQueryChanged = viewModel::setSearchQuery,
                                    onToggleViewMode = viewModel::setExplorerViewMode,
                                    onOpenFile = { p, ctrl, shift -> viewModel.openFile(p, ctrl, shift) },
                                    onOpenAdjacentWindow = { p ->
                                        uiState.activeProject?.let { onOpenAdjacentWindow(it.id, p) }
                                    },
                                    onDeleteFile = viewModel::deleteFile,
                                    onInboundDrop = { act, ev, folder ->
                                        viewModel.handleInboundDrop(act, localCtx, ev, folder)
                                    },
                                    onTextInputFocusChanged = updateTextFocus,
                                    modifier = Modifier.fillMaxSize()
                                )

                                StudioSection.EDITOR -> CodeEditorPane(
                                    activeFilePath = uiState.activeFilePath,
                                    code = uiState.activeEditorCode,
                                    fontScale = uiState.editorFontScale,
                                    autoImportOnTheFly = uiState.autoImportOnTheFly,
                                    dockPosition = uiState.paletteDockPosition,
                                    completionSuggestions = uiState.completionSuggestions,
                                    ambiguousImports = uiState.ambiguousImports,
                                    indexedSymbolCount = uiState.indexedSymbolCount,
                                    declaredLibraryCount = uiState.declaredLibraries.size,
                                    isComposeMultiplatform = uiState.isComposeMultiplatform,
                                    jumpToLineRequest = uiState.jumpToLineRequest,
                                    requestInitialEditorFocus = !showNewFileDialog && !showNewProjectDialog && !showShortcutsDialog,
                                    onCodeChanged = viewModel::onEditorCodeChanged,
                                    onApplyCompletion = viewModel::applyCompletionSuggestion,
                                    onResolveAmbiguousImport = viewModel::resolveAmbiguousImport,
                                    onTriggerAutoImportAndOptimize = viewModel::runAutoImportAndOptimizeNow,
                                    onCheckImportAtCursor = viewModel::checkImportAtCursorOrFile,
                                    onOptimizeImportsOnly = viewModel::optimizeImportsOnly,
                                formattingIssueCount = uiState.formattingDiagnostics.size,
                                onCheckFormattingNow = viewModel::checkFormattingNow,
                                onReformatCodeNow = viewModel::reformatActiveFileNow,
                                isRunningAiPrompt = uiState.isRunningAiPrompt,
                                onSubmitAiPrompt = viewModel::submitAntigravityPrompt,
                                    onSyncGradleDependencies = viewModel::syncGradleDependencies,
onOpenLibrariesManager = viewModel::openLibrariesManager,
autoHotReloadEnabled = uiState.autoHotReloadEnabled,
isHotReloading = uiState.isHotReloading,
hotReloadCount = uiState.hotReloadCount,
onTriggerHotReload = viewModel::triggerHotReloadNow,
onRestartActivity = viewModel::restartActivityNow,
onToggleAutoHotReload = viewModel::setAutoHotReloadEnabled,
                                    onToggleAutoImportOnTheFly = viewModel::setAutoImportOnTheFly,
                                    onInsertSnippet = viewModel::insertComposeSnippet,
                                    onCycleDockPosition = viewModel::setPaletteDockPosition,
                                    onZoomFactor = viewModel::adjustEditorZoom,
                                    onSaveAll = viewModel::saveDirtyFilesSync,
                                    onPrintPdf = { act -> viewModel.printActiveFile(act) },
                                    onToggleFullscreen = onToggleFullscreen,
                                    onClearJumpToLine = viewModel::clearJumpToLineRequest,
                                    onInboundDrop = { act, ev, folder ->
                                        viewModel.handleInboundDrop(act, localCtx, ev, folder)
                                    },
                                    onTextInputFocusChanged = updateTextFocus,
                                    modifier = Modifier.fillMaxSize()
                                )

                                StudioSection.BUILD -> InspectorAndDaemonPane(
                                    selectedTab = uiState.inspectorTab,
                                    activeFilePath = uiState.activeFilePath,
                                    activeCode = uiState.activeEditorCode,
                                    composablePreviews = uiState.composablePreviews,
                                    declaredLibraries = uiState.declaredLibraries,
                                    libraryPresets = uiState.libraryPresets,
                                    downloadedCoordinates = uiState.downloadedCoordinates,
                                    availableKmpTargets = uiState.availableKmpTargets,
                                    selectedKmpTarget = uiState.selectedKmpTarget,
                                    hasVersionCatalogFile = uiState.hasVersionCatalogFile,
                                    useVersionCatalogWhenAvailable = uiState.useVersionCatalogWhenAvailable,
                                    primaryBuildGradlePath = uiState.primaryBuildGradlePath,
                                    isDownloadingLibrary = uiState.isDownloadingLibrary,
                                    indexedSymbolCount = uiState.indexedSymbolCount,
                                    isComposeMultiplatform = uiState.isComposeMultiplatform,
                                    isBuilding = uiState.isBuilding,
                                    latestBuild = uiState.latestBuild,
                                    isNetworkOnline = uiState.isNetworkOnline,
                                    daemonConfig = uiState.daemonConfig,
                                    daemonStatus = uiState.daemonStatus,
                                    activeProject = uiState.activeProject,
                                    showDaemonSectionDirectly = false,
                                    onSelectTab = viewModel::selectInspectorTab,
                                    onRunBuildAndDeploy = viewModel::runBuildAndDeploy,
                                    onSyncGradleDependencies = viewModel::syncGradleDependencies,
                                    onSelectKmpTarget = viewModel::setSelectedKmpTarget,
                                    onToggleUseVersionCatalog = viewModel::setUseVersionCatalogWhenAvailable,
                                    onDownloadAndInstallLibrary = viewModel::downloadAndInstallLibrary,
                                    onJumpToDiagnostic = viewModel::jumpToDiagnostic,
                                isFixingWithGemini = uiState.isFixingWithGemini,
                                onQuickFixDiagnostics = { viewModel.applyQuickFixForDiagnostics() },
                                onFixWithGemini = { viewModel.fixDiagnosticsWithGemini() },
                                onApplyClipboardFix = viewModel::applyFixedCodeFromClipboard,
                                    onExportApkViaSaf = onRequestExportApkSaf,
                                    onUpdateDaemonConfig = viewModel::updateDaemonConfig,
                                    onRefreshDaemonStatus = viewModel::refreshDaemonConnection,
mavenSearchQuery = uiState.mavenSearchQuery,
mavenSearchResults = uiState.mavenSearchResults,
isSearchingMaven = uiState.isSearchingMaven,
onMavenSearchQueryChanged = viewModel::setMavenSearchQuery,
onSearchMaven = viewModel::searchMavenRepositories,
availableUpdates = uiState.availableUpdates,
isCheckingUpdates = uiState.isCheckingUpdates,
updatesCheckedOnce = uiState.updatesCheckedOnce,
onCheckUpdates = viewModel::checkDependencyUpdates,
onApplyUpdate = viewModel::applyDependencyUpdate,
connectedDevices = uiState.connectedDevices,
selectedDeviceSerial = uiState.selectedDeviceSerial,
autoHotReloadEnabled = uiState.autoHotReloadEnabled,
isHotReloading = uiState.isHotReloading,
hotReloadCount = uiState.hotReloadCount,
lastHotReloadResult = uiState.lastHotReloadResult,
onRefreshDevices = viewModel::refreshConnectedDevices,
onSelectDevice = viewModel::selectTargetDevice,
onPairWireless = viewModel::pairWirelessDevice,
onConnectWireless = viewModel::connectWirelessDevice,
onToggleAutoHotReload = viewModel::setAutoHotReloadEnabled,
onTriggerHotReload = viewModel::triggerHotReloadNow,
onRestartActivity = viewModel::restartActivityNow,
                                    onTextInputFocusChanged = updateTextFocus,
                                    modifier = Modifier.fillMaxSize()
                                )

                                StudioSection.DAEMON -> InspectorAndDaemonPane(
                                    selectedTab = InspectorTab.BUILD_DEPLOY,
                                    activeFilePath = uiState.activeFilePath,
                                    activeCode = uiState.activeEditorCode,
                                    composablePreviews = uiState.composablePreviews,
                                    declaredLibraries = uiState.declaredLibraries,
                                    libraryPresets = uiState.libraryPresets,
                                    downloadedCoordinates = uiState.downloadedCoordinates,
                                    availableKmpTargets = uiState.availableKmpTargets,
                                    selectedKmpTarget = uiState.selectedKmpTarget,
                                    hasVersionCatalogFile = uiState.hasVersionCatalogFile,
                                    useVersionCatalogWhenAvailable = uiState.useVersionCatalogWhenAvailable,
                                    primaryBuildGradlePath = uiState.primaryBuildGradlePath,
                                    isDownloadingLibrary = uiState.isDownloadingLibrary,
                                    indexedSymbolCount = uiState.indexedSymbolCount,
                                    isComposeMultiplatform = uiState.isComposeMultiplatform,
                                    isBuilding = uiState.isBuilding,
                                    latestBuild = uiState.latestBuild,
                                    isNetworkOnline = uiState.isNetworkOnline,
                                    daemonConfig = uiState.daemonConfig,
                                    daemonStatus = uiState.daemonStatus,
                                    activeProject = uiState.activeProject,
                                    showDaemonSectionDirectly = true,
                                    onSelectTab = viewModel::selectInspectorTab,
                                    onRunBuildAndDeploy = viewModel::runBuildAndDeploy,
                                    onSyncGradleDependencies = viewModel::syncGradleDependencies,
                                    onSelectKmpTarget = viewModel::setSelectedKmpTarget,
                                    onToggleUseVersionCatalog = viewModel::setUseVersionCatalogWhenAvailable,
                                    onDownloadAndInstallLibrary = viewModel::downloadAndInstallLibrary,
                                    onJumpToDiagnostic = viewModel::jumpToDiagnostic,
                                isFixingWithGemini = uiState.isFixingWithGemini,
                                onQuickFixDiagnostics = { viewModel.applyQuickFixForDiagnostics() },
                                onFixWithGemini = { viewModel.fixDiagnosticsWithGemini() },
                                onApplyClipboardFix = viewModel::applyFixedCodeFromClipboard,
                                    onExportApkViaSaf = onRequestExportApkSaf,
                                    onUpdateDaemonConfig = viewModel::updateDaemonConfig,
                                    onRefreshDaemonStatus = viewModel::refreshDaemonConnection,
mavenSearchQuery = uiState.mavenSearchQuery,
mavenSearchResults = uiState.mavenSearchResults,
isSearchingMaven = uiState.isSearchingMaven,
onMavenSearchQueryChanged = viewModel::setMavenSearchQuery,
onSearchMaven = viewModel::searchMavenRepositories,
availableUpdates = uiState.availableUpdates,
isCheckingUpdates = uiState.isCheckingUpdates,
updatesCheckedOnce = uiState.updatesCheckedOnce,
onCheckUpdates = viewModel::checkDependencyUpdates,
onApplyUpdate = viewModel::applyDependencyUpdate,
connectedDevices = uiState.connectedDevices,
selectedDeviceSerial = uiState.selectedDeviceSerial,
autoHotReloadEnabled = uiState.autoHotReloadEnabled,
isHotReloading = uiState.isHotReloading,
hotReloadCount = uiState.hotReloadCount,
lastHotReloadResult = uiState.lastHotReloadResult,
onRefreshDevices = viewModel::refreshConnectedDevices,
onSelectDevice = viewModel::selectTargetDevice,
onPairWireless = viewModel::pairWirelessDevice,
onConnectWireless = viewModel::connectWirelessDevice,
onToggleAutoHotReload = viewModel::setAutoHotReloadEnabled,
onTriggerHotReload = viewModel::triggerHotReloadNow,
onRestartActivity = viewModel::restartActivityNow,
                                    onTextInputFocusChanged = updateTextFocus,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    } else {
                        // >= 600.dp: Single NavigationRail + 2 content panes (600..1359.dp) or 3 content panes (>= 1360.dp)
                        val localCtx = androidx.compose.ui.platform.LocalContext.current
                        Row(modifier = Modifier.fillMaxSize()) {
                            NavigationRail(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .widthIn(min = 88.dp)
                                    .fillMaxHeight()
                                    .testTag("side_nav_rail")
                            ) {
                                Spacer(modifier = Modifier.height(8.dp))
                                StudioSection.entries.forEach { sec ->
                                    NavigationRailItem(
                                        selected = uiState.activeSection == sec,
                                        onClick = { viewModel.selectSection(sec) },
                                        icon = {
                                            Icon(
                                                imageVector = sectionIcon(sec),
                                                contentDescription = sec.shortLabel
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = sec.shortLabel,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        },
                                        modifier = Modifier
                                            .desktopTouchTarget()
                                            .pointerHoverIcon(PointerIcon.Hand)
                                    )
                                }
                            }

                            // Remaining width budget after NavigationRail
                            BoxWithConstraints(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .padding(end = 10.dp, top = 6.dp, bottom = 10.dp)
                            ) {
                                val contentBudget = maxWidth
                                val dividerWidth = 12.dp

                                if (isThreePaneDesktop && halfOpenedFold?.orientation != FoldingFeature.Orientation.VERTICAL) {
                                    // >= 1360.dp: 3 Panes (Explorer | Primary Code Editor >= 420.dp | Inspector)
                                    val maxLeft = (contentBudget.value - rightInspectorWidthDp - 420f - 24f)
                                        .coerceAtLeast(260f)
                                    val clampedLeft = leftExplorerWidthDp.coerceIn(260f, maxLeft)
                                    val maxRight = (contentBudget.value - clampedLeft - 420f - 24f)
                                        .coerceAtLeast(260f)
                                    val clampedRight = rightInspectorWidthDp.coerceIn(260f, maxRight)

                                    Row(modifier = Modifier.fillMaxSize()) {
                                        ProjectExplorerPane(
                                            projects = uiState.projects,
                                            activeProject = uiState.activeProject,
                                            files = visibleFiles,
                                            selectedPaths = uiState.selectedFilePaths,
                                            activeFilePath = uiState.activeFilePath,
                                            fileFilter = uiState.fileFilter,
                                            searchQuery = uiState.searchQuery,
                                            viewMode = uiState.explorerViewMode,
                                            requestWorkspaceFocus = false,
                                            resolvePhysicalFile = { rel ->
                                                uiState.activeProject?.let { repository.resolvePhysicalFile(it.id, rel) }
                                            },
                                            onSelectProject = viewModel::selectProject,
onCloseActiveProject = viewModel::closeActiveProject,
                                            onRequestNewProjectDialog = { showNewProjectDialog = true },
                                            onRequestNewFileDialog = { showNewFileDialog = true },
                                            onRequestOpenSafFolder = onRequestOpenSafFolder,
                                            onFilterSelected = viewModel::setFileFilter,
                                            onSearchQueryChanged = viewModel::setSearchQuery,
                                            onToggleViewMode = viewModel::setExplorerViewMode,
                                            onOpenFile = { p, ctrl, shift -> viewModel.openFile(p, ctrl, shift) },
                                            onOpenAdjacentWindow = { p ->
                                                uiState.activeProject?.let { onOpenAdjacentWindow(it.id, p) }
                                            },
                                            onDeleteFile = viewModel::deleteFile,
                                            onInboundDrop = { act, ev, folder ->
                                                viewModel.handleInboundDrop(act, localCtx, ev, folder)
                                            },
                                            onTextInputFocusChanged = updateTextFocus,
                                            modifier = Modifier
                                                .width(clampedLeft.dp)
                                                .fillMaxHeight()
                                        )

                                        ResizableSplitDivider(
                                            width = dividerWidth,
                                            testTag = "primary_split_divider",
                                            onDragDeltaDp = { deltaDp ->
                                                leftExplorerWidthDp = (clampedLeft + deltaDp).coerceIn(260f, maxLeft)
                                            }
                                        )

                                        CodeEditorPane(
                                            activeFilePath = uiState.activeFilePath,
                                            code = uiState.activeEditorCode,
                                            fontScale = uiState.editorFontScale,
                                            autoImportOnTheFly = uiState.autoImportOnTheFly,
                                            dockPosition = uiState.paletteDockPosition,
                                            completionSuggestions = uiState.completionSuggestions,
                                            ambiguousImports = uiState.ambiguousImports,
                                            indexedSymbolCount = uiState.indexedSymbolCount,
                                            declaredLibraryCount = uiState.declaredLibraries.size,
                                            isComposeMultiplatform = uiState.isComposeMultiplatform,
                                            jumpToLineRequest = uiState.jumpToLineRequest,
                                            requestInitialEditorFocus = !showNewFileDialog && !showNewProjectDialog && !showShortcutsDialog,
                                            onCodeChanged = viewModel::onEditorCodeChanged,
                                            onApplyCompletion = viewModel::applyCompletionSuggestion,
                                            onResolveAmbiguousImport = viewModel::resolveAmbiguousImport,
                                            onTriggerAutoImportAndOptimize = viewModel::runAutoImportAndOptimizeNow,
                                            onCheckImportAtCursor = viewModel::checkImportAtCursorOrFile,
                                            onOptimizeImportsOnly = viewModel::optimizeImportsOnly,
                                formattingIssueCount = uiState.formattingDiagnostics.size,
                                onCheckFormattingNow = viewModel::checkFormattingNow,
                                onReformatCodeNow = viewModel::reformatActiveFileNow,
                                isRunningAiPrompt = uiState.isRunningAiPrompt,
                                onSubmitAiPrompt = viewModel::submitAntigravityPrompt,
                                            onSyncGradleDependencies = viewModel::syncGradleDependencies,
onOpenLibrariesManager = viewModel::openLibrariesManager,
autoHotReloadEnabled = uiState.autoHotReloadEnabled,
isHotReloading = uiState.isHotReloading,
hotReloadCount = uiState.hotReloadCount,
onTriggerHotReload = viewModel::triggerHotReloadNow,
onRestartActivity = viewModel::restartActivityNow,
onToggleAutoHotReload = viewModel::setAutoHotReloadEnabled,
                                            onToggleAutoImportOnTheFly = viewModel::setAutoImportOnTheFly,
                                            onInsertSnippet = viewModel::insertComposeSnippet,
                                            onCycleDockPosition = viewModel::setPaletteDockPosition,
                                            onZoomFactor = viewModel::adjustEditorZoom,
                                            onSaveAll = viewModel::saveDirtyFilesSync,
                                            onPrintPdf = { act -> viewModel.printActiveFile(act) },
                                            onToggleFullscreen = onToggleFullscreen,
                                            onClearJumpToLine = viewModel::clearJumpToLineRequest,
                                            onInboundDrop = { act, ev, folder ->
                                                viewModel.handleInboundDrop(act, localCtx, ev, folder)
                                            },
                                            onTextInputFocusChanged = updateTextFocus,
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight()
                                        )

                                        ResizableSplitDivider(
                                            width = dividerWidth,
                                            testTag = "secondary_split_divider",
                                            onDragDeltaDp = { deltaDp ->
                                                rightInspectorWidthDp = (clampedRight - deltaDp).coerceIn(260f, maxRight)
                                            }
                                        )

                                        InspectorAndDaemonPane(
                                            selectedTab = uiState.inspectorTab,
                                            activeFilePath = uiState.activeFilePath,
                                            activeCode = uiState.activeEditorCode,
                                            composablePreviews = uiState.composablePreviews,
                                            declaredLibraries = uiState.declaredLibraries,
                                            libraryPresets = uiState.libraryPresets,
                                            downloadedCoordinates = uiState.downloadedCoordinates,
                                            availableKmpTargets = uiState.availableKmpTargets,
                                            selectedKmpTarget = uiState.selectedKmpTarget,
                                            hasVersionCatalogFile = uiState.hasVersionCatalogFile,
                                            useVersionCatalogWhenAvailable = uiState.useVersionCatalogWhenAvailable,
                                            primaryBuildGradlePath = uiState.primaryBuildGradlePath,
                                            isDownloadingLibrary = uiState.isDownloadingLibrary,
                                            indexedSymbolCount = uiState.indexedSymbolCount,
                                            isComposeMultiplatform = uiState.isComposeMultiplatform,
                                            isBuilding = uiState.isBuilding,
                                            latestBuild = uiState.latestBuild,
                                            isNetworkOnline = uiState.isNetworkOnline,
                                            daemonConfig = uiState.daemonConfig,
                                            daemonStatus = uiState.daemonStatus,
                                            activeProject = uiState.activeProject,
                                            showDaemonSectionDirectly = uiState.activeSection == StudioSection.DAEMON,
                                            onSelectTab = viewModel::selectInspectorTab,
                                            onRunBuildAndDeploy = viewModel::runBuildAndDeploy,
                                            onSyncGradleDependencies = viewModel::syncGradleDependencies,
                                            onSelectKmpTarget = viewModel::setSelectedKmpTarget,
                                            onToggleUseVersionCatalog = viewModel::setUseVersionCatalogWhenAvailable,
                                            onDownloadAndInstallLibrary = viewModel::downloadAndInstallLibrary,
                                            onJumpToDiagnostic = viewModel::jumpToDiagnostic,
                                isFixingWithGemini = uiState.isFixingWithGemini,
                                onQuickFixDiagnostics = { viewModel.applyQuickFixForDiagnostics() },
                                onFixWithGemini = { viewModel.fixDiagnosticsWithGemini() },
                                onApplyClipboardFix = viewModel::applyFixedCodeFromClipboard,
                                            onExportApkViaSaf = onRequestExportApkSaf,
                                            onUpdateDaemonConfig = viewModel::updateDaemonConfig,
                                            onRefreshDaemonStatus = viewModel::refreshDaemonConnection,
mavenSearchQuery = uiState.mavenSearchQuery,
mavenSearchResults = uiState.mavenSearchResults,
isSearchingMaven = uiState.isSearchingMaven,
onMavenSearchQueryChanged = viewModel::setMavenSearchQuery,
onSearchMaven = viewModel::searchMavenRepositories,
availableUpdates = uiState.availableUpdates,
isCheckingUpdates = uiState.isCheckingUpdates,
updatesCheckedOnce = uiState.updatesCheckedOnce,
onCheckUpdates = viewModel::checkDependencyUpdates,
onApplyUpdate = viewModel::applyDependencyUpdate,
connectedDevices = uiState.connectedDevices,
selectedDeviceSerial = uiState.selectedDeviceSerial,
autoHotReloadEnabled = uiState.autoHotReloadEnabled,
isHotReloading = uiState.isHotReloading,
hotReloadCount = uiState.hotReloadCount,
lastHotReloadResult = uiState.lastHotReloadResult,
onRefreshDevices = viewModel::refreshConnectedDevices,
onSelectDevice = viewModel::selectTargetDevice,
onPairWireless = viewModel::pairWirelessDevice,
onConnectWireless = viewModel::connectWirelessDevice,
onToggleAutoHotReload = viewModel::setAutoHotReloadEnabled,
onTriggerHotReload = viewModel::triggerHotReloadNow,
onRestartActivity = viewModel::restartActivityNow,
                                            onTextInputFocusChanged = updateTextFocus,
                                            modifier = Modifier
                                                .width(clampedRight.dp)
                                                .fillMaxHeight()
                                        )
                                    }
                                } else {
                                    // 600..1359.dp (and Vertical Book Foldable): At most 2 content panes, primary >= 420.dp!
                                    val showInspectorSecond =
                                        uiState.activeSection == StudioSection.BUILD ||
                                            uiState.activeSection == StudioSection.DAEMON
                                    val maxSideWidth = (contentBudget.value - 420f - dividerWidth.value)
                                        .coerceAtLeast(260f)
                                    val clampedSide = leftExplorerWidthDp.coerceIn(260f, maxSideWidth)

                                    Row(modifier = Modifier.fillMaxSize()) {
                                        if (!showInspectorSecond) {
                                            ProjectExplorerPane(
                                                projects = uiState.projects,
                                                activeProject = uiState.activeProject,
                                                files = visibleFiles,
                                                selectedPaths = uiState.selectedFilePaths,
                                                activeFilePath = uiState.activeFilePath,
                                                fileFilter = uiState.fileFilter,
                                                searchQuery = uiState.searchQuery,
                                                viewMode = uiState.explorerViewMode,
                                                requestWorkspaceFocus = false,
                                                resolvePhysicalFile = { rel ->
                                                    uiState.activeProject?.let { repository.resolvePhysicalFile(it.id, rel) }
                                                },
                                                onSelectProject = viewModel::selectProject,
onCloseActiveProject = viewModel::closeActiveProject,
                                                onRequestNewProjectDialog = { showNewProjectDialog = true },
                                                onRequestNewFileDialog = { showNewFileDialog = true },
                                                onRequestOpenSafFolder = onRequestOpenSafFolder,
                                                onFilterSelected = viewModel::setFileFilter,
                                                onSearchQueryChanged = viewModel::setSearchQuery,
                                                onToggleViewMode = viewModel::setExplorerViewMode,
                                                onOpenFile = { p, ctrl, shift -> viewModel.openFile(p, ctrl, shift) },
                                                onOpenAdjacentWindow = { p ->
                                                    uiState.activeProject?.let { onOpenAdjacentWindow(it.id, p) }
                                                },
                                                onDeleteFile = viewModel::deleteFile,
                                                onInboundDrop = { act, ev, folder ->
                                                    viewModel.handleInboundDrop(act, localCtx, ev, folder)
                                                },
                                                onTextInputFocusChanged = updateTextFocus,
                                                modifier = Modifier
                                                    .width(clampedSide.dp)
                                                    .fillMaxHeight()
                                            )

                                            ResizableSplitDivider(
                                                width = dividerWidth,
                                                testTag = "primary_split_divider",
                                                onDragDeltaDp = { deltaDp ->
                                                    leftExplorerWidthDp = (clampedSide + deltaDp).coerceIn(260f, maxSideWidth)
                                                }
                                            )

                                            CodeEditorPane(
                                                activeFilePath = uiState.activeFilePath,
                                                code = uiState.activeEditorCode,
                                                fontScale = uiState.editorFontScale,
                                                autoImportOnTheFly = uiState.autoImportOnTheFly,
                                                dockPosition = uiState.paletteDockPosition,
                                                completionSuggestions = uiState.completionSuggestions,
                                                ambiguousImports = uiState.ambiguousImports,
                                                indexedSymbolCount = uiState.indexedSymbolCount,
                                                declaredLibraryCount = uiState.declaredLibraries.size,
                                                isComposeMultiplatform = uiState.isComposeMultiplatform,
                                                jumpToLineRequest = uiState.jumpToLineRequest,
                                                requestInitialEditorFocus = !showNewFileDialog && !showNewProjectDialog && !showShortcutsDialog,
                                                onCodeChanged = viewModel::onEditorCodeChanged,
                                                onApplyCompletion = viewModel::applyCompletionSuggestion,
                                                onResolveAmbiguousImport = viewModel::resolveAmbiguousImport,
                                                onTriggerAutoImportAndOptimize = viewModel::runAutoImportAndOptimizeNow,
                                                onCheckImportAtCursor = viewModel::checkImportAtCursorOrFile,
                                                onOptimizeImportsOnly = viewModel::optimizeImportsOnly,
                                formattingIssueCount = uiState.formattingDiagnostics.size,
                                onCheckFormattingNow = viewModel::checkFormattingNow,
                                onReformatCodeNow = viewModel::reformatActiveFileNow,
                                isRunningAiPrompt = uiState.isRunningAiPrompt,
                                onSubmitAiPrompt = viewModel::submitAntigravityPrompt,
                                                onSyncGradleDependencies = viewModel::syncGradleDependencies,
onOpenLibrariesManager = viewModel::openLibrariesManager,
autoHotReloadEnabled = uiState.autoHotReloadEnabled,
isHotReloading = uiState.isHotReloading,
hotReloadCount = uiState.hotReloadCount,
onTriggerHotReload = viewModel::triggerHotReloadNow,
onRestartActivity = viewModel::restartActivityNow,
onToggleAutoHotReload = viewModel::setAutoHotReloadEnabled,
                                                onToggleAutoImportOnTheFly = viewModel::setAutoImportOnTheFly,
                                                onInsertSnippet = viewModel::insertComposeSnippet,
                                                onCycleDockPosition = viewModel::setPaletteDockPosition,
                                                onZoomFactor = viewModel::adjustEditorZoom,
                                                onSaveAll = viewModel::saveDirtyFilesSync,
                                                onPrintPdf = { act -> viewModel.printActiveFile(act) },
                                                onToggleFullscreen = onToggleFullscreen,
                                                onClearJumpToLine = viewModel::clearJumpToLineRequest,
                                                onInboundDrop = { act, ev, folder ->
                                                    viewModel.handleInboundDrop(act, localCtx, ev, folder)
                                                },
                                                onTextInputFocusChanged = updateTextFocus,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxHeight()
                                            )
                                        } else {
                                            CodeEditorPane(
                                                activeFilePath = uiState.activeFilePath,
                                                code = uiState.activeEditorCode,
                                                fontScale = uiState.editorFontScale,
                                                autoImportOnTheFly = uiState.autoImportOnTheFly,
                                                dockPosition = uiState.paletteDockPosition,
                                                completionSuggestions = uiState.completionSuggestions,
                                                ambiguousImports = uiState.ambiguousImports,
                                                indexedSymbolCount = uiState.indexedSymbolCount,
                                                declaredLibraryCount = uiState.declaredLibraries.size,
                                                isComposeMultiplatform = uiState.isComposeMultiplatform,
                                                jumpToLineRequest = uiState.jumpToLineRequest,
                                                requestInitialEditorFocus = !showNewFileDialog && !showNewProjectDialog && !showShortcutsDialog,
                                                onCodeChanged = viewModel::onEditorCodeChanged,
                                                onApplyCompletion = viewModel::applyCompletionSuggestion,
                                                onResolveAmbiguousImport = viewModel::resolveAmbiguousImport,
                                                onTriggerAutoImportAndOptimize = viewModel::runAutoImportAndOptimizeNow,
                                                onCheckImportAtCursor = viewModel::checkImportAtCursorOrFile,
                                                onOptimizeImportsOnly = viewModel::optimizeImportsOnly,
                                formattingIssueCount = uiState.formattingDiagnostics.size,
                                onCheckFormattingNow = viewModel::checkFormattingNow,
                                onReformatCodeNow = viewModel::reformatActiveFileNow,
                                isRunningAiPrompt = uiState.isRunningAiPrompt,
                                onSubmitAiPrompt = viewModel::submitAntigravityPrompt,
                                                onSyncGradleDependencies = viewModel::syncGradleDependencies,
onOpenLibrariesManager = viewModel::openLibrariesManager,
autoHotReloadEnabled = uiState.autoHotReloadEnabled,
isHotReloading = uiState.isHotReloading,
hotReloadCount = uiState.hotReloadCount,
onTriggerHotReload = viewModel::triggerHotReloadNow,
onRestartActivity = viewModel::restartActivityNow,
onToggleAutoHotReload = viewModel::setAutoHotReloadEnabled,
                                                onToggleAutoImportOnTheFly = viewModel::setAutoImportOnTheFly,
                                                onInsertSnippet = viewModel::insertComposeSnippet,
                                                onCycleDockPosition = viewModel::setPaletteDockPosition,
                                                onZoomFactor = viewModel::adjustEditorZoom,
                                                onSaveAll = viewModel::saveDirtyFilesSync,
                                                onPrintPdf = { act -> viewModel.printActiveFile(act) },
                                                onToggleFullscreen = onToggleFullscreen,
                                                onClearJumpToLine = viewModel::clearJumpToLineRequest,
                                                onInboundDrop = { act, ev, folder ->
                                                    viewModel.handleInboundDrop(act, localCtx, ev, folder)
                                                },
                                                onTextInputFocusChanged = updateTextFocus,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxHeight()
                                            )

                                            ResizableSplitDivider(
                                                width = dividerWidth,
                                                testTag = "primary_split_divider",
                                                onDragDeltaDp = { deltaDp ->
                                                    leftExplorerWidthDp = (clampedSide - deltaDp).coerceIn(260f, maxSideWidth)
                                                }
                                            )

                                            InspectorAndDaemonPane(
                                                selectedTab = uiState.inspectorTab,
                                                activeFilePath = uiState.activeFilePath,
                                                activeCode = uiState.activeEditorCode,
                                                composablePreviews = uiState.composablePreviews,
                                                declaredLibraries = uiState.declaredLibraries,
                                                libraryPresets = uiState.libraryPresets,
                                                downloadedCoordinates = uiState.downloadedCoordinates,
                                                availableKmpTargets = uiState.availableKmpTargets,
                                                selectedKmpTarget = uiState.selectedKmpTarget,
                                                hasVersionCatalogFile = uiState.hasVersionCatalogFile,
                                                useVersionCatalogWhenAvailable = uiState.useVersionCatalogWhenAvailable,
                                                primaryBuildGradlePath = uiState.primaryBuildGradlePath,
                                                isDownloadingLibrary = uiState.isDownloadingLibrary,
                                                indexedSymbolCount = uiState.indexedSymbolCount,
                                                isComposeMultiplatform = uiState.isComposeMultiplatform,
                                                isBuilding = uiState.isBuilding,
                                                latestBuild = uiState.latestBuild,
                                                isNetworkOnline = uiState.isNetworkOnline,
                                                daemonConfig = uiState.daemonConfig,
                                                daemonStatus = uiState.daemonStatus,
                                                activeProject = uiState.activeProject,
                                                showDaemonSectionDirectly = uiState.activeSection == StudioSection.DAEMON,
                                                onSelectTab = viewModel::selectInspectorTab,
                                                onRunBuildAndDeploy = viewModel::runBuildAndDeploy,
                                                onSyncGradleDependencies = viewModel::syncGradleDependencies,
                                                onSelectKmpTarget = viewModel::setSelectedKmpTarget,
                                                onToggleUseVersionCatalog = viewModel::setUseVersionCatalogWhenAvailable,
                                                onDownloadAndInstallLibrary = viewModel::downloadAndInstallLibrary,
                                                onJumpToDiagnostic = viewModel::jumpToDiagnostic,
                                isFixingWithGemini = uiState.isFixingWithGemini,
                                onQuickFixDiagnostics = { viewModel.applyQuickFixForDiagnostics() },
                                onFixWithGemini = { viewModel.fixDiagnosticsWithGemini() },
                                onApplyClipboardFix = viewModel::applyFixedCodeFromClipboard,
                                                onExportApkViaSaf = onRequestExportApkSaf,
                                                onUpdateDaemonConfig = viewModel::updateDaemonConfig,
                                                onRefreshDaemonStatus = viewModel::refreshDaemonConnection,
mavenSearchQuery = uiState.mavenSearchQuery,
mavenSearchResults = uiState.mavenSearchResults,
isSearchingMaven = uiState.isSearchingMaven,
onMavenSearchQueryChanged = viewModel::setMavenSearchQuery,
onSearchMaven = viewModel::searchMavenRepositories,
availableUpdates = uiState.availableUpdates,
isCheckingUpdates = uiState.isCheckingUpdates,
updatesCheckedOnce = uiState.updatesCheckedOnce,
onCheckUpdates = viewModel::checkDependencyUpdates,
onApplyUpdate = viewModel::applyDependencyUpdate,
connectedDevices = uiState.connectedDevices,
selectedDeviceSerial = uiState.selectedDeviceSerial,
autoHotReloadEnabled = uiState.autoHotReloadEnabled,
isHotReloading = uiState.isHotReloading,
hotReloadCount = uiState.hotReloadCount,
lastHotReloadResult = uiState.lastHotReloadResult,
onRefreshDevices = viewModel::refreshConnectedDevices,
onSelectDevice = viewModel::selectTargetDevice,
onPairWireless = viewModel::pairWirelessDevice,
onConnectWireless = viewModel::connectWirelessDevice,
onToggleAutoHotReload = viewModel::setAutoHotReloadEnabled,
onTriggerHotReload = viewModel::triggerHotReloadNow,
onRestartActivity = viewModel::restartActivityNow,
                                                onTextInputFocusChanged = updateTextFocus,
                                                modifier = Modifier
                                                    .width(clampedSide.dp)
                                                    .fillMaxHeight()
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp)
                    )
                }

                // Bottom NavigationBar ONLY below 600.dp!
                if (isCompact) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.testTag("bottom_nav_bar")
                    ) {
                        StudioSection.entries.forEach { sec ->
                            NavigationBarItem(
                                selected = uiState.activeSection == sec,
                                onClick = { viewModel.selectSection(sec) },
                                icon = {
                                    Icon(
                                        imageVector = sectionIcon(sec),
                                        contentDescription = sec.shortLabel
                                    )
                                },
                                label = {
                                    Text(
                                        text = sec.shortLabel,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                modifier = Modifier.desktopTouchTarget()
                            )
                        }
                    }
                }
            }
        }
    }

    // GitHub Push Dialog (bounded <= 560.dp, immediate Esc dismiss)
    if (showGitHubDialog) {
        var repoUrlDraft by rememberSaveable(uiState.gitHubRepoUrl) { mutableStateOf(uiState.gitHubRepoUrl) }
        var branchDraft by rememberSaveable(uiState.gitHubBranch) { mutableStateOf(uiState.gitHubBranch) }
        var tokenDraft by rememberSaveable(uiState.gitHubToken) { mutableStateOf(uiState.gitHubToken) }
        var commitMsgDraft by rememberSaveable { mutableStateOf("") }
        var createNewRepoDraft by rememberSaveable { mutableStateOf(false) }
        var newRepoNameDraft by rememberSaveable(uiState.activeProject?.name) {
            mutableStateOf(uiState.activeProject?.name?.replace(" ", "-") ?: "mon-projet")
        }
        var isPrivateRepoDraft by rememberSaveable { mutableStateOf(false) }
        val context = LocalContext.current

        Dialog(
            onDismissRequest = { showGitHubDialog = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .onPreviewKeyEvent { ev ->
                        if (ev.key == Key.Escape && ev.type == KeyEventType.KeyDown) {
                            showGitHubDialog = false
                            true
                        } else false
                    }
                    .testTag("github_push_dialog")
            ) {
                Column(
                    modifier = Modifier
                        .padding(20.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Pusher sur GitHub",
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = "Envoie ton code sur GitHub (dépôt existant ou nouveau dépôt sous https://github.com/${uiState.gitHubOwnerLogin}/).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .desktopTouchTarget()
                            .pointerHoverIcon(PointerIcon.Hand)
                            .toggleable(
                                value = createNewRepoDraft,
                                role = Role.Checkbox,
                                onValueChange = { createNewRepoDraft = it }
                            )
                            .testTag("github_create_new_repo_toggle")
                    ) {
                        Checkbox(checked = createNewRepoDraft, onCheckedChange = null)
                        Text(
                            text = "Créer un nouveau dépôt sur https://github.com/${uiState.gitHubOwnerLogin}/",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }

                    if (createNewRepoDraft) {
                        OutlinedTextField(
                            value = newRepoNameDraft,
                            onValueChange = { newRepoNameDraft = it },
                            label = { Text("Nom du nouveau dépôt GitHub") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("github_new_repo_name_field")
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .desktopTouchTarget()
                                .pointerHoverIcon(PointerIcon.Hand)
                                .toggleable(
                                    value = isPrivateRepoDraft,
                                    role = Role.Checkbox,
                                    onValueChange = { isPrivateRepoDraft = it }
                                )
                        ) {
                            Checkbox(checked = isPrivateRepoDraft, onCheckedChange = null)
                            Text("Dépôt privé", style = MaterialTheme.typography.bodyMedium)
                        }
                    } else {
                        OutlinedTextField(
                            value = repoUrlDraft,
                            onValueChange = { repoUrlDraft = it },
                            label = { Text("URL du dépôt GitHub") },
                            placeholder = { Text("https://github.com/jfauchon94-lgtm/test/") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("github_repo_url_field")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = branchDraft,
                            onValueChange = { branchDraft = it },
                            label = { Text("Branche") },
                            singleLine = true,
                            modifier = Modifier.weight(0.35f)
                        )
                        OutlinedTextField(
                            value = commitMsgDraft,
                            onValueChange = { commitMsgDraft = it },
                            label = { Text("Message de commit (optionnel)") },
                            singleLine = true,
                            modifier = Modifier.weight(0.65f)
                        )
                    }

                    OutlinedTextField(
                        value = tokenDraft,
                        onValueChange = { tokenDraft = it },
                        label = { Text("Jeton GitHub (Personal Access Token · droits repo + workflow)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("github_token_field")
                    )

                    uiState.lastGitHubResult?.let { ghRes ->
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = if (ghRes.success) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.errorContainer
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = ghRes.message,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                val linkUrl = ghRes.repoUrl
                                if (ghRes.success && linkUrl.isNotBlank()) {
                                    FilledTonalButton(
                                        onClick = {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Intent.ACTION_VIEW, Uri.parse(linkUrl))
                                                )
                                            }
                                        },
                                        modifier = Modifier
                                            .desktopTouchTarget()
                                            .pointerHoverIcon(PointerIcon.Hand)
                                    ) {
                                        Text(
                                            text = "Ouvrir le dépôt GitHub",
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                    ) {
                        FilledTonalButton(
                            onClick = { showGitHubDialog = false },
                            modifier = Modifier.desktopTouchTarget()
                        ) {
                            Text("Fermer", maxLines = 1, softWrap = false)
                        }
                        Button(
                            enabled = !uiState.isPushingToGitHub,
                            onClick = {
                                viewModel.pushToGitHub(
                                    repoUrl = repoUrlDraft,
                                    branch = branchDraft,
                                    commitMessage = commitMsgDraft,
                                    githubToken = tokenDraft,
                                    createNewRepo = createNewRepoDraft,
                                    newRepoName = newRepoNameDraft,
                                    ownerLogin = uiState.gitHubOwnerLogin,
                                    isPrivate = isPrivateRepoDraft
                                )
                            },
                            modifier = Modifier
                                .desktopTouchTarget()
                                .pointerHoverIcon(PointerIcon.Hand)
                                .testTag("github_push_confirm_button")
                        ) {
                            Text(
                                text = if (uiState.isPushingToGitHub) "Envoi..." else "Pusher sur GitHub",
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }

    // New Kotlin / Compose File Dialog (Drafts in rememberSaveable survive recreate()!)
    if (showNewFileDialog) {
        Dialog(
            onDismissRequest = { showNewFileDialog = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .onPreviewKeyEvent { ev ->
                        if (ev.key == Key.Escape && ev.type == KeyEventType.KeyDown) {
                            showNewFileDialog = false
                            true
                        } else false
                    }
                    .testTag("new_file_dialog")
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Nouveau fichier Kotlin / Compose", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(
                        value = newFileNameDraft,
                        onValueChange = { newFileNameDraft = it },
                        singleLine = true,
                        label = { Text("Chemin relatif dans le projet") },
                        modifier = Modifier
                            .widthIn(max = 480.dp)
                            .fillMaxWidth()
                            .onFocusChanged { updateTextFocus(it.isFocused) }
                            .testTag("new_file_name_input")
                    )
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .desktopTouchTarget()
                            .toggleable(
                                value = newFileComposableDraft,
                                role = Role.Checkbox,
                                onValueChange = { newFileComposableDraft = it }
                            )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Checkbox(checked = newFileComposableDraft, onCheckedChange = null)
                            Text("Générer un modèle @Composable avec @Preview")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        FilledTonalButton(
                            onClick = { showNewFileDialog = false },
                            modifier = Modifier.desktopTouchTarget()
                        ) {
                            Text("Annuler", maxLines = 1, softWrap = false)
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = {
                                viewModel.createNewFile(newFileNameDraft, newFileComposableDraft)
                                showNewFileDialog = false
                            },
                            modifier = Modifier
                                .desktopTouchTarget()
                                .testTag("confirm_create_file_button")
                        ) {
                            Text("Créer", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }

    // New Project Dialog (Jetpack Compose vs Compose Multiplatform)
    if (showNewProjectDialog) {
        Dialog(
            onDismissRequest = { showNewProjectDialog = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .onPreviewKeyEvent { ev ->
                        if (ev.key == Key.Escape && ev.type == KeyEventType.KeyDown) {
                            showNewProjectDialog = false
                            true
                        } else false
                    }
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Créer un projet Studio", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(
                        value = newProjectNameDraft,
                        onValueChange = { newProjectNameDraft = it },
                        singleLine = true,
                        label = { Text("Nom du projet") },
                        modifier = Modifier
                            .widthIn(max = 480.dp)
                            .fillMaxWidth()
                            .onFocusChanged { updateTextFocus(it.isFocused) }
                    )
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .desktopTouchTarget()
                            .toggleable(
                                value = newProjectCmpDraft,
                                role = Role.Checkbox,
                                onValueChange = { newProjectCmpDraft = it }
                            )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Checkbox(checked = newProjectCmpDraft, onCheckedChange = null)
                            Text("Architecture Compose Multiplatform (commonMain)")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        FilledTonalButton(
                            onClick = { showNewProjectDialog = false },
                            modifier = Modifier.desktopTouchTarget()
                        ) {
                            Text("Annuler", maxLines = 1, softWrap = false)
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = {
                                viewModel.createNewProject(newProjectNameDraft, newProjectCmpDraft)
                                showNewProjectDialog = false
                            },
                            modifier = Modifier.desktopTouchTarget()
                        ) {
                            Text("Créer le projet", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }

    // Keyboard Shortcuts Reference Dialog (Opened by F1, dismissed immediately on Esc with zero Tabs!)
    if (showShortcutsDialog) {
        Dialog(
            onDismissRequest = { showShortcutsDialog = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            ImmediateEscContainer(onDismiss = { showShortcutsDialog = false }) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                        .testTag("shortcuts_help_dialog")
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Raccourcis clavier GoogleBook OS",
                            style = MaterialTheme.typography.titleLarge
                        )
                        ShortcutRow("Ctrl + O", "Ouvrir / Importer un dossier projet")
                        ShortcutRow("Alt + Entrée", "Vérifier / importer le symbole sous le curseur")
                        ShortcutRow("Ctrl + Alt + O", "Optimiser et trier les imports")
                        ShortcutRow("F6", "Synchroniser libs.versions.toml & build.gradle.kts")
                        ShortcutRow("Ctrl + S", "Enregistrer tous les fichiers modifiés")
                        ShortcutRow("F5", "Compiler & Déployer l'APK (assembleDebug)")
                        ShortcutRow("F10", "Apply Changes sur GoogleBook & appareils USB / Wi-Fi")
                        ShortcutRow("Ctrl + F10", "Redémarrer l'activité sur GoogleBook & appareil")
                        ShortcutRow("F9", "Exécuter les tests unitaires JVM")
                        ShortcutRow("Ctrl + Molette", "Zoomer / Dézoomer le code")
                        ShortcutRow("Triple-clic + Ctrl + C", "Sélectionner et copier une ligne entière")
                        ShortcutRow("Échap (Esc)", "Fermer immédiatement un menu ou dialogue")

                        FilledTonalButton(
                            onClick = { showShortcutsDialog = false },
                            modifier = Modifier
                                .desktopTouchTarget()
                                .align(Alignment.End)
                        ) {
                            Text("Fermer", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutRow(keys: String, description: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = MaterialTheme.shapes.extraSmall
        ) {
            Text(
                text = keys,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun MergedCaptionTabBar(
    windowWidth: Dp,
    hasActiveProject: Boolean = true,
    openTabs: List<String>,
    activeFilePath: String?,
    dirtyPaths: Set<String>,
    isBuilding: Boolean,
    isDaemonConnected: Boolean,
    deployTargetMode: DeployTargetMode,
    onSelectDeployTarget: (DeployTargetMode) -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onRunDeploy: () -> Unit,
    onApplyChanges: () -> Unit,
    onRestartActivity: () -> Unit,
    onOpenGitHubPush: () -> Unit = {},
    isPushingToGitHub: Boolean = false,
    onOpenDaemonStatus: () -> Unit,
    onAutoImportNow: () -> Unit,
    onSaveAll: () -> Unit,
    onOpenCurrentInAdjacentWindow: () -> Unit,
    onOpenProjectFolderSaf: () -> Unit,
    onCloseProject: () -> Unit,
    onImportFileSaf: () -> Unit,
    onExportSnapshotSaf: () -> Unit,
    onImportSnapshotSaf: () -> Unit,
    onOpenShortcutsHelp: () -> Unit
) {
    val localView = LocalView.current
    val density = LocalDensity.current
    val captionTopPx = WindowInsets.captionBar.getTop(density)
    val statusTopDp = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    val maxSingleRectWidthPx = with(density) { (windowWidth * 0.45f).roundToPx().coerceAtLeast(120) }

    val exclusionRectsMap = remember { mutableStateMapOf<String, Rect>() }
    var overflowExpanded by rememberSaveable { mutableStateOf(false) }

    SideEffect {
        val rects = exclusionRectsMap.values.toList()
        ViewCompat.setSystemGestureExclusionRects(localView, rects)
    }

    fun recordBounds(key: String, composeRect: androidx.compose.ui.geometry.Rect) {
        val w = (composeRect.right - composeRect.left).toInt().coerceAtMost(maxSingleRectWidthPx)
        val h = (composeRect.bottom - composeRect.top).toInt()
        if (w > 0 && h > 0) {
            exclusionRectsMap[key] = Rect(
                composeRect.left.toInt(),
                composeRect.top.toInt(),
                composeRect.left.toInt() + w,
                composeRect.bottom.toInt()
            )
        }
    }

    val topPad = if (captionTopPx > 0) 0.dp else statusTopDp

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = topPad)
            .systemGestureExclusion()
            .semantics {
                exclusionRectCount = exclusionRectsMap.size
            }
            .testTag("merged_caption_tab_bar")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Scrollable open file tabs in merged desktop caption bar
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (openTabs.isEmpty()) {
                    Text(
                        text = "Android Studio for GoogleBook",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                } else {
                    openTabs.forEach { tabPath ->
                        val isSelected = tabPath == activeFilePath
                        val isDirty = dirtyPaths.contains(tabPath)
                        val fileName = tabPath.substringAfterLast('/')
                        val interaction = remember(tabPath) { MutableInteractionSource() }

                        Surface(
                            shape = CircleShape,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            }
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .desktopTouchTarget()
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .hoverable(interaction)
                                        .clickable(interactionSource = interaction, indication = null) {
                                            onSelectTab(tabPath)
                                        }
                                        .onGloballyPositioned { coords ->
                                            recordBounds("tab_$tabPath", coords.boundsInWindow())
                                        }
                                        .padding(start = 14.dp, end = 6.dp)
                                        .testTag("editor_tab_$fileName")
                                ) {
                                    Text(
                                        text = if (isDirty) "$fileName •" else fileName,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }

                                StudioTooltipIconButton(
                                    tooltip = "Fermer $fileName",
                                    icon = Icons.Default.Close,
                                    onClick = { onCloseTab(tabPath) },
                                    modifier = Modifier
                                        .onGloballyPositioned { coords ->
                                            recordBounds("close_$tabPath", coords.boundsInWindow())
                                        }
                                        .testTag("close_tab_$fileName")
                                )
                            }
                        }
                    }
                }
            }

            var targetMenuExpanded by remember { mutableStateOf(false) }

            // Compact Android Studio New UI action cluster: Daemon dot · Target selector · Run · Apply Changes · Restart · Overflow
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .desktopTouchTarget()
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(onClick = onOpenDaemonStatus)
                    .onGloballyPositioned { coords ->
                        recordBounds("cta_daemon_dot", coords.boundsInWindow())
                    }
                    .testTag("toolbar_daemon_status_dot")
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (isDaemonConnected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    modifier = Modifier.size(10.dp)
                ) {}
            }

            // Deploy destination selector (GoogleBook / USB & Wi-Fi / Tous)
            Box {
                val targetIcon = when (deployTargetMode) {
                    DeployTargetMode.GOOGLEBOOK_ONLY -> Icons.Default.LaptopChromebook
                    DeployTargetMode.PHYSICAL_DEVICE_ONLY -> Icons.Default.Smartphone
                    DeployTargetMode.BOTH -> Icons.Default.Devices
                }
                FilledTonalButton(
                    onClick = { targetMenuExpanded = true },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .onGloballyPositioned { coords ->
                            recordBounds("cta_deploy_target", coords.boundsInWindow())
                        }
                        .testTag("toolbar_deploy_target_button")
                ) {
                    Icon(targetIcon, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = deployTargetMode.shortLabel,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false
                    )
                    Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(16.dp))
                }

                DropdownMenu(
                    expanded = targetMenuExpanded,
                    onDismissRequest = { targetMenuExpanded = false }
                ) {
                    ImmediateEscContainer(onDismiss = { targetMenuExpanded = false }) {
                        Column {
                            DeployTargetMode.entries.forEach { mode ->
                                val itemIcon = when (mode) {
                                    DeployTargetMode.GOOGLEBOOK_ONLY -> Icons.Default.LaptopChromebook
                                    DeployTargetMode.PHYSICAL_DEVICE_ONLY -> Icons.Default.Smartphone
                                    DeployTargetMode.BOTH -> Icons.Default.Devices
                                }
                                DropdownMenuItem(
                                    leadingIcon = { Icon(itemIcon, contentDescription = null) },
                                    trailingIcon = if (mode == deployTargetMode) {
                                        { Icon(Icons.Default.Check, contentDescription = null) }
                                    } else null,
                                    text = { Text(mode.fullLabel, maxLines = 1, softWrap = false) },
                                    onClick = {
                                        targetMenuExpanded = false
                                        onSelectDeployTarget(mode)
                                    },
                                    modifier = Modifier
                                        .desktopTouchTarget()
                                        .testTag("deploy_target_option_${mode.name}")
                                )
                            }
                        }
                    }
                }
            }

            if (hasActiveProject) {
                StudioTooltipIconButton(
                    tooltip = "Exécuter / Déployer APK",
                    icon = Icons.Default.PlayArrow,
                    onClick = { if (!isBuilding) onRunDeploy() },
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            recordBounds("cta_run_deploy", coords.boundsInWindow())
                        }
                        .testTag("toolbar_run_button")
                )

                StudioTooltipIconButton(
                    tooltip = "Apply Changes (F10) — sans redémarrage",
                    icon = Icons.Default.Bolt,
                    onClick = { if (!isBuilding) onApplyChanges() },
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            recordBounds("cta_apply_changes", coords.boundsInWindow())
                        }
                        .testTag("toolbar_apply_changes_button")
                )

                StudioTooltipIconButton(
                    tooltip = "Redémarrer l'activité (Ctrl+F10)",
                    icon = Icons.Default.RestartAlt,
                    onClick = onRestartActivity,
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            recordBounds("cta_restart_activity", coords.boundsInWindow())
                        }
                        .testTag("toolbar_restart_activity_button")
                )
            }

            // Overflow actions collapsed cleanly into ⋮
            Box {
                StudioTooltipIconButton(
                    tooltip = "Plus d'actions Studio",
                    icon = Icons.Default.MoreVert,
                    onClick = { overflowExpanded = true },
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            recordBounds("cta_overflow", coords.boundsInWindow())
                        }
                        .testTag("toolbar_overflow_button")
                )

                DropdownMenu(
                    expanded = overflowExpanded,
                    onDismissRequest = { overflowExpanded = false }
                ) {
                    ImmediateEscContainer(onDismiss = { overflowExpanded = false }) {
                        Column {
                            DropdownMenuItem(
                                text = { Text("Pusher le code sur GitHub...", maxLines = 1, softWrap = false) },
                                onClick = {
                                    overflowExpanded = false
                                    if (!isPushingToGitHub) onOpenGitHubPush()
                                },
                                modifier = Modifier.desktopTouchTarget()
                            )
                            DropdownMenuItem(
                                text = { Text("Ouvrir / Importer un dossier projet...", maxLines = 1, softWrap = false) },
                                onClick = {
                                    overflowExpanded = false
                                    onOpenProjectFolderSaf()
                                },
                                modifier = Modifier.desktopTouchTarget()
                            )
                            DropdownMenuItem(
                                text = { Text("Fermer le projet", maxLines = 1, softWrap = false) },
                                onClick = {
                                    overflowExpanded = false
                                    onCloseProject()
                                },
                                modifier = Modifier
                                    .desktopTouchTarget()
                                    .testTag("close_project_button")
                            )
                            DropdownMenuItem(
                                text = { Text("Auto-Import & Optimiser (Alt+Entrée)", maxLines = 1, softWrap = false) },
                                onClick = {
                                    overflowExpanded = false
                                    onAutoImportNow()
                                },
                                modifier = Modifier.desktopTouchTarget()
                            )
                            DropdownMenuItem(
                                text = { Text("Enregistrer tout (Ctrl+S)", maxLines = 1, softWrap = false) },
                                onClick = {
                                    overflowExpanded = false
                                    onSaveAll()
                                },
                                modifier = Modifier.desktopTouchTarget()
                            )
                            DropdownMenuItem(
                                text = { Text("Ouvrir en fenêtre adjacente", maxLines = 1, softWrap = false) },
                                onClick = {
                                    overflowExpanded = false
                                    onOpenCurrentInAdjacentWindow()
                                },
                                modifier = Modifier.desktopTouchTarget()
                            )
                            DropdownMenuItem(
                                text = { Text("Importer un fichier (SAF)", maxLines = 1, softWrap = false) },
                                onClick = {
                                    overflowExpanded = false
                                    onImportFileSaf()
                                },
                                modifier = Modifier.desktopTouchTarget()
                            )
                            DropdownMenuItem(
                                text = { Text("Exporter snapshot JSON (SAF)", maxLines = 1, softWrap = false) },
                                onClick = {
                                    overflowExpanded = false
                                    onExportSnapshotSaf()
                                },
                                modifier = Modifier.desktopTouchTarget()
                            )
                            DropdownMenuItem(
                                text = { Text("Importer snapshot JSON (SAF)", maxLines = 1, softWrap = false) },
                                onClick = {
                                    overflowExpanded = false
                                    onImportSnapshotSaf()
                                },
                                modifier = Modifier.desktopTouchTarget()
                            )
                            DropdownMenuItem(
                                text = { Text("Raccourcis clavier (F1)", maxLines = 1, softWrap = false) },
                                onClick = {
                                    overflowExpanded = false
                                    onOpenShortcutsHelp()
                                },
                                modifier = Modifier.desktopTouchTarget()
                            )
                        }
                    }
                }
            }

            // Reserve >= 144.dp for GoogleBook OS window caption controls when caption bar overlaps
            if (captionTopPx > 0) {
                Spacer(modifier = Modifier.width(148.dp))
            }
        }
    }
}

@Composable
private fun ResizableSplitDivider(
    width: Dp,
    testTag: String,
    onDragDeltaDp: (Float) -> Unit
) {
    val density = LocalDensity.current
    val latestCallback by rememberUpdatedState(onDragDeltaDp)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(width)
            .fillMaxHeight()
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerInput(density) {
                detectHorizontalDragGestures { change, dragAmountPx ->
                    change.consume()
                    val deltaDp = with(density) { dragAmountPx.toDp().value }
                    latestCallback(deltaDp)
                }
            }
            .testTag(testTag)
    ) {
        Box(
            modifier = Modifier
                .width(2.dp)
                .height(48.dp)
                .background(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    shape = CircleShape
                )
        )
    }
}

private fun sectionIcon(section: StudioSection) = when (section) {
    StudioSection.PROJECT -> Icons.Default.Folder
    StudioSection.EDITOR -> Icons.Default.Code
    StudioSection.BUILD -> Icons.Default.Build
    StudioSection.DAEMON -> Icons.Default.CloudQueue
}

private fun repositoryContextFallback(activity: Activity?): Activity =
    requireNotNull(activity)


@Composable
private fun WelcomeStudioPane(
    recentProjects: List<com.droid.smallstudio.data.WorkspaceProject>,
    onNewProject: () -> Unit,
    onOpenFolder: () -> Unit,
    onImportSnapshot: () -> Unit,
    onOpenRecent: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .padding(12.dp)
            .testTag("welcome_screen"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .padding(24.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Android Studio for GoogleBook", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Créez un projet ou ouvrez un dossier existant pour commencer.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onNewProject,
                    modifier = Modifier
                        .fillMaxWidth()
                        .desktopTouchTarget()
                        .testTag("welcome_new_project_button")
                ) { Text("Nouveau projet Kotlin / Compose", maxLines = 1) }
                FilledTonalButton(
                    onClick = onOpenFolder,
                    modifier = Modifier
                        .fillMaxWidth()
                        .desktopTouchTarget()
                        .testTag("welcome_open_folder_button")
                ) { Text("Ouvrir / Importer un dossier projet", maxLines = 1) }
                FilledTonalButton(
                    onClick = onImportSnapshot,
                    modifier = Modifier
                        .fillMaxWidth()
                        .desktopTouchTarget()
                ) { Text("Importer un snapshot JSON", maxLines = 1) }
                Text("Projets récents", style = MaterialTheme.typography.titleMedium)
                if (recentProjects.isEmpty()) {
                    Text(
                        "Aucun projet ouvert récemment",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    recentProjects.forEach { proj ->
                        FilledTonalButton(
                            onClick = { onOpenRecent(proj.id) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .desktopTouchTarget()
                        ) {
                            Text(
                                if (proj.isComposeMultiplatform) "${proj.name} (CMP)" else proj.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
