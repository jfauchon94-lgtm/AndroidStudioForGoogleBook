package com.droid.smallstudio.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.droid.smallstudio.data.BuildDiagnostic
import com.droid.smallstudio.data.BuildRunRecord
import com.droid.smallstudio.data.BuildSeverity
import com.droid.smallstudio.data.CatalogLibraryPreset
import com.droid.smallstudio.data.CompiledApkArtifact
import com.droid.smallstudio.data.DaemonPairingConfig
import com.droid.smallstudio.data.DaemonCommandBuilder
import com.droid.smallstudio.data.DaemonStatus
import com.droid.smallstudio.data.WorkspaceProject
import com.droid.smallstudio.data.ConnectedPhysicalDevice
import com.droid.smallstudio.data.DependencyUpdate
import com.droid.smallstudio.data.HotReloadResult
import com.droid.smallstudio.data.MavenSearchArtifact
import com.droid.smallstudio.domain.autoimport.DeclaredLibrary
import com.droid.smallstudio.domain.autoimport.KmpTargetSourceSet
import com.droid.smallstudio.ui.InspectorTab
import java.io.File

@Composable
fun InspectorAndDaemonPane(
    selectedTab: InspectorTab,
    activeFilePath: String?,
    activeCode: String,
    composablePreviews: List<String>,
    declaredLibraries: List<DeclaredLibrary> = emptyList(),
    libraryPresets: List<CatalogLibraryPreset> = emptyList(),
    downloadedCoordinates: Set<String> = emptySet(),
    availableKmpTargets: List<KmpTargetSourceSet> = listOf(KmpTargetSourceSet.ANDROID_APP),
    selectedKmpTarget: KmpTargetSourceSet = KmpTargetSourceSet.ANDROID_APP,
    hasVersionCatalogFile: Boolean = false,
    useVersionCatalogWhenAvailable: Boolean = true,
    primaryBuildGradlePath: String = "app/build.gradle.kts",
    isDownloadingLibrary: Boolean = false,
    indexedSymbolCount: Int = 0,
    isComposeMultiplatform: Boolean,
    isBuilding: Boolean,
    latestBuild: BuildRunRecord?,
    isNetworkOnline: Boolean,
    daemonConfig: DaemonPairingConfig,
    daemonStatus: DaemonStatus,
    activeProject: WorkspaceProject? = null,
    showDaemonSectionDirectly: Boolean = false,
    onSelectTab: (InspectorTab) -> Unit,
    onRunBuildAndDeploy: (String) -> Unit,
    onSyncGradleDependencies: () -> Unit = {},
    onSelectKmpTarget: (KmpTargetSourceSet) -> Unit = {},
    onToggleUseVersionCatalog: (Boolean) -> Unit = {},
    onDownloadAndInstallLibrary: (String, String, String, KmpTargetSourceSet?) -> Unit = { _, _, _, _ -> },
    onJumpToDiagnostic: (BuildDiagnostic) -> Unit,
    onExportApkViaSaf: (CompiledApkArtifact) -> Unit,
    onUpdateDaemonConfig: (DaemonPairingConfig) -> Unit,
    onRefreshDaemonStatus: () -> Unit,
    mavenSearchQuery: String = "",
    mavenSearchResults: List<MavenSearchArtifact> = emptyList(),
    isSearchingMaven: Boolean = false,
    onMavenSearchQueryChanged: (String) -> Unit = {},
    onSearchMaven: () -> Unit = {},
    availableUpdates: List<DependencyUpdate> = emptyList(),
    isCheckingUpdates: Boolean = false,
    updatesCheckedOnce: Boolean = false,
    onCheckUpdates: () -> Unit = {},
    onApplyUpdate: (DependencyUpdate, String) -> Unit = { _, _ -> },
    connectedDevices: List<ConnectedPhysicalDevice> = emptyList(),
    selectedDeviceSerial: String? = null,
    autoHotReloadEnabled: Boolean = false,
    isHotReloading: Boolean = false,
    hotReloadCount: Int = 0,
    lastHotReloadResult: HotReloadResult? = null,
    onRefreshDevices: () -> Unit = {},
    onSelectDevice: (String) -> Unit = {},
    onPairWireless: (String, String) -> Unit = { _, _ -> },
    onConnectWireless: (String) -> Unit = {},
    onToggleAutoHotReload: (Boolean) -> Unit = {},
    onTriggerHotReload: () -> Unit = {},
    onRestartActivity: () -> Unit = {},
    isFixingWithGemini: Boolean = false,
    onQuickFixDiagnostics: () -> Unit = {},
    onFixWithGemini: () -> Unit = {},
    onApplyClipboardFix: (String) -> Unit = {},
    onTextInputFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()

    Surface(
        modifier = modifier.testTag("inspector_and_daemon_pane"),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = MaterialTheme.shapes.large
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!showDaemonSectionDirectly) {
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .widthIn(max = 480.dp)
                        .fillMaxWidth()
                ) {
                    InspectorTab.entries.forEachIndexed { index, tab ->
                        SegmentedButton(
                            selected = selectedTab == tab,
                            onClick = { onSelectTab(tab) },
                            shape = SegmentedButtonDefaults.itemShape(index, InspectorTab.entries.size),
                            modifier = Modifier
                                .desktopTouchTarget()
                                .pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Text(text = tab.label, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }

            Row(modifier = Modifier.weight(1f)) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(scrollState),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (showDaemonSectionDirectly) {
                        DaemonPairingSection(
                            isNetworkOnline = isNetworkOnline,
                            daemonConfig = daemonConfig,
                            daemonStatus = daemonStatus,
                            activeProject = activeProject,
                            onUpdateDaemonConfig = onUpdateDaemonConfig,
                            onRefreshDaemonStatus = onRefreshDaemonStatus,
                            onTextInputFocusChanged = onTextInputFocusChanged
                        )
                    } else if (selectedTab == InspectorTab.PREVIEW) {
                        LiveComposePreviewSection(
                            activeFilePath = activeFilePath,
                            activeCode = activeCode,
                            composablePreviews = composablePreviews,
                            isComposeMultiplatform = isComposeMultiplatform
                        )
                    } else if (selectedTab == InspectorTab.LIBRARIES) {
                        LibrariesDownloadAndTargetSection(
                            isComposeMultiplatform = isComposeMultiplatform,
                            primaryBuildGradlePath = primaryBuildGradlePath,
                            declaredLibraries = declaredLibraries,
                            libraryPresets = libraryPresets,
                            downloadedCoordinates = downloadedCoordinates,
                            availableKmpTargets = availableKmpTargets,
                            selectedKmpTarget = selectedKmpTarget,
                            hasVersionCatalogFile = hasVersionCatalogFile,
                            useVersionCatalogWhenAvailable = useVersionCatalogWhenAvailable,
                            isDownloadingLibrary = isDownloadingLibrary,
                            indexedSymbolCount = indexedSymbolCount,
                            onSelectKmpTarget = onSelectKmpTarget,
                            onToggleUseVersionCatalog = onToggleUseVersionCatalog,
                            onDownloadAndInstallLibrary = onDownloadAndInstallLibrary,
                            onSyncGradleDependencies = onSyncGradleDependencies,
                            mavenSearchQuery = mavenSearchQuery,
                            mavenSearchResults = mavenSearchResults,
                            isSearchingMaven = isSearchingMaven,
                            onMavenSearchQueryChanged = onMavenSearchQueryChanged,
                            onSearchMaven = onSearchMaven,
                            availableUpdates = availableUpdates,
                            isCheckingUpdates = isCheckingUpdates,
                            updatesCheckedOnce = updatesCheckedOnce,
                            onCheckUpdates = onCheckUpdates,
                            onApplyUpdate = onApplyUpdate,
                            onTextInputFocusChanged = onTextInputFocusChanged
                        )
                    } else {
                        BuildAndDeploySection(
                            isBuilding = isBuilding,
                            isFixingWithGemini = isFixingWithGemini,
                            latestBuild = latestBuild,
                            extraDiagnostics = lastHotReloadResult?.diagnostics.orEmpty(),
                            daemonStatus = daemonStatus,
                            activeProject = activeProject,
                            onRunBuildAndDeploy = onRunBuildAndDeploy,
                            onJumpToDiagnostic = onJumpToDiagnostic,
                            onQuickFixDiagnostics = onQuickFixDiagnostics,
                            onFixWithGemini = onFixWithGemini,
                            onApplyClipboardFix = onApplyClipboardFix,
                            onExportApkViaSaf = onExportApkViaSaf,
                            onShareApk = { apk ->
                                val f = File(apk.localPath)
                                if (f.exists()) {
                                    runCatching {
                                        val uri = FileProvider.getUriForFile(
                                            context,
                                            "${context.packageName}.fileprovider",
                                            f
                                        )
                                        val share = Intent(Intent.ACTION_SEND).apply {
                                            type = "application/vnd.android.package-archive"
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(Intent.createChooser(share, "Déployer / Partager l'APK"))
                                    }
                                }
                            },
                            onTextInputFocusChanged = onTextInputFocusChanged
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        PhysicalDevicesSection(
                            devices = connectedDevices,
                            selectedSerial = selectedDeviceSerial,
                            autoHotReload = autoHotReloadEnabled,
                            isHotReloading = isHotReloading,
                            hotReloadCount = hotReloadCount,
                            lastResult = lastHotReloadResult,
                            onRefresh = onRefreshDevices,
                            onSelect = onSelectDevice,
                            onPair = onPairWireless,
                            onConnect = onConnectWireless,
                            onToggleAuto = onToggleAutoHotReload,
                            onTextInputFocusChanged = onTextInputFocusChanged
                        )
                    }
                }
                VerticalScrollStateScrollbar(scrollState = scrollState)
            }
        }
    }
}

@Composable
private fun LiveComposePreviewSection(
    activeFilePath: String?,
    activeCode: String,
    composablePreviews: List<String>,
    isComposeMultiplatform: Boolean
) {
    var simulatedCounter by rememberSaveable { mutableStateOf(1) }

    Text(
        text = "Aperçu Compose en direct",
        style = MaterialTheme.typography.titleLarge
    )
    Text(
        text = if (isComposeMultiplatform) {
            "Cible : Compose Multiplatform (Android & GoogleBook Desktop)"
        } else {
            "Cible : Jetpack Compose Material 3 (GoogleBook OS)"
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    if (composablePreviews.isEmpty()) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Aucune fonction @Composable détectée",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = "Ajoutez une fonction annotée @Composable dans ${activeFilePath?.substringAfterLast('/') ?: "le fichier actif"} pour générer un aperçu interactif.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    } else {
        val extractedLiterals = remember(activeCode) {
            Regex("\"([^\"\\\\]{2,48})\"")
                .findAll(activeCode)
                .map { it.groupValues[1] }
                .filter { !it.contains("androidx.") && !it.contains("org.jetbrains") && !it.contains("com.") }
                .distinct()
                .take(4)
                .toList()
        }

        composablePreviews.forEach { fnName ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .clipToBounds()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "@Composable $fnName()",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = "État #$simulatedCounter",
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (extractedLiterals.isNotEmpty()) {
                                extractedLiterals.forEachIndexed { idx, literal ->
                                    Text(
                                        text = literal,
                                        style = if (idx == 0) {
                                            MaterialTheme.typography.titleMedium
                                        } else {
                                            MaterialTheme.typography.bodyMedium
                                        }
                                    )
                                }
                            } else {
                                Text(
                                    text = "Rendu simulé de $fnName",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }

                            FilledTonalButton(
                                onClick = { simulatedCounter++ },
                                shape = CircleShape,
                                modifier = Modifier
                                    .desktopTouchTarget()
                                    .pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Text("Simuler recomposition", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BuildAndDeploySection(
    isBuilding: Boolean,
    isFixingWithGemini: Boolean = false,
    latestBuild: BuildRunRecord?,
    extraDiagnostics: List<BuildDiagnostic> = emptyList(),
    daemonStatus: DaemonStatus,
    activeProject: WorkspaceProject?,
    onRunBuildAndDeploy: (String) -> Unit,
    onJumpToDiagnostic: (BuildDiagnostic) -> Unit,
    onQuickFixDiagnostics: () -> Unit = {},
    onFixWithGemini: () -> Unit = {},
    onApplyClipboardFix: (String) -> Unit = {},
    onExportApkViaSaf: (CompiledApkArtifact) -> Unit,
    onShareApk: (CompiledApkArtifact) -> Unit,
    onTextInputFocusChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current

    Text(
        text = "Compilation & Déploiement GoogleBook",
        style = MaterialTheme.typography.titleLarge
    )

    if (!daemonStatus.connected) {
        var copiedNotice by remember { mutableStateOf(false) }
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Démon Linux VM non connecté",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Text(
                    text = "Sans le démon Linux VM, Exécuter effectue uniquement une vérification syntaxique et ne génère pas d'APK.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
                FilledTonalButton(
                    onClick = {
                        copyDaemonCommandAndOpenTerminal(context, activeProject)
                        copiedNotice = true
                    },
                    shape = CircleShape,
                    modifier = Modifier
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .testTag("launch_terminal_daemon_button")
                ) {
                    Text(
                        text = if (copiedNotice) "Commande copiée · Coller dans Terminal" else "Copier commande & Ouvrir Terminal",
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }

    // Run / Apply Changes / Restart live exclusively in the top bar (zero duplicates)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FilledTonalButton(
            onClick = { onRunBuildAndDeploy("testDebugUnitTest") },
            enabled = !isBuilding,
            shape = CircleShape,
            modifier = Modifier
                .desktopTouchTarget()
                .pointerHoverIcon(PointerIcon.Hand)
        ) {
            Text("Lancer les tests", maxLines = 1, softWrap = false)
        }
    }

    if (isBuilding) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }

    if (latestBuild != null) {
        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (latestBuild.success) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.errorContainer
                }
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (latestBuild.success) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                        contentDescription = null
                    )
                    Text(
                        text = if (latestBuild.success) {
                            "Build ${latestBuild.taskName} réussi (${latestBuild.durationMs} ms)"
                        } else {
                            "Échec ${latestBuild.taskName} (${latestBuild.durationMs} ms)"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                val apk = latestBuild.apk
                if (apk != null) {
                    Text(
                        text = "${apk.fileName} · ${apk.sizeBytes / 1024} Ko · SHA-256 : ${apk.sha256.take(12)}...",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { onExportApkViaSaf(apk) },
                            shape = CircleShape,
                            modifier = Modifier
                                .desktopTouchTarget()
                                .pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Text("Exporter APK (SAF)", maxLines = 1, softWrap = false)
                        }
                        FilledTonalButton(
                            onClick = { onShareApk(apk) },
                            shape = CircleShape,
                            modifier = Modifier
                                .desktopTouchTarget()
                                .pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Partager", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }

        // Clickable diagnostics jumping straight to file & line (Build or Hot Reload)
        val displayedDiagnostics = extraDiagnostics.ifEmpty { latestBuild.diagnostics }
        val hasFixableErrors = displayedDiagnostics.isNotEmpty() || !latestBuild.success
        if (hasFixableErrors) {
            Text(
                text = if (displayedDiagnostics.isNotEmpty()) {
                    "Diagnostics compilateur (${displayedDiagnostics.size})"
                } else {
                    "Correction des erreurs de compilation"
                },
                style = MaterialTheme.typography.titleMedium
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilledTonalButton(
                        onClick = onQuickFixDiagnostics,
                        enabled = !isFixingWithGemini,
                        shape = CircleShape,
                        modifier = Modifier
                            .desktopTouchTarget()
                            .pointerHoverIcon(PointerIcon.Hand)
                            .testTag("quick_fix_diagnostics_button")
                    ) {
                        Text("Quick Fix local", maxLines = 1, softWrap = false)
                    }
                }
                item {
                    Button(
                        onClick = onFixWithGemini,
                        enabled = !isFixingWithGemini,
                        shape = CircleShape,
                        modifier = Modifier
                            .desktopTouchTarget()
                            .pointerHoverIcon(PointerIcon.Hand)
                            .testTag("fix_with_gemini_button")
                    ) {
                        Text(
                            text = if (isFixingWithGemini) "Antigravity corrige..." else "Corriger avec Antigravity",
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            onApplyClipboardFix(clipText)
                        },
                        enabled = !isFixingWithGemini,
                        shape = CircleShape,
                        modifier = Modifier
                            .desktopTouchTarget()
                            .pointerHoverIcon(PointerIcon.Hand)
                            .testTag("paste_gemini_fix_button")
                    ) {
                        Text("Coller correctif", maxLines = 1, softWrap = false)
                    }
                }
            }
            if (isFixingWithGemini) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            displayedDiagnostics.forEach { diag ->
                val interaction = remember { MutableInteractionSource() }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .hoverable(interaction)
                        .clickable(interactionSource = interaction, indication = null) {
                            onJumpToDiagnostic(diag)
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (diag.severity == BuildSeverity.ERROR) {
                                Icons.Default.ErrorOutline
                            } else {
                                Icons.Default.WarningAmber
                            },
                            contentDescription = null,
                            tint = if (diag.severity == BuildSeverity.ERROR) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.tertiary
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${diag.file.substringAfterLast('/')}:${diag.line}",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                text = diag.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Read-only copyable BasicTextField build log (supports triple-click paragraph selection + Ctrl+C!)
        var logFieldValue by remember(latestBuild.logOutput) {
            mutableStateOf(TextFieldValue(latestBuild.logOutput, TextRange.Zero))
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth()
        ) {
            BasicTextField(
                value = logFieldValue,
                onValueChange = { logFieldValue = it.copy(text = latestBuild.logOutput) },
                readOnly = true,
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = MaterialTheme.typography.labelSmall.fontSize,
                    lineHeight = MaterialTheme.typography.labelSmall.lineHeight,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(12.dp)
                    .onFocusChanged { onTextInputFocusChanged(it.isFocused) }
                    .tripleClickParagraphSelection(
                        currentTextProvider = { logFieldValue.text },
                        currentCursorProvider = { logFieldValue.selection.start },
                        onSelectParagraph = { range ->
                            logFieldValue = logFieldValue.copy(selection = range)
                        }
                    )
                    .onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown &&
                            (ev.isCtrlPressed || ev.isMetaPressed) &&
                            ev.key == Key.C &&
                            !logFieldValue.selection.collapsed
                        ) {
                            val selected = logFieldValue.text.substring(
                                logFieldValue.selection.min,
                                logFieldValue.selection.max
                            )
                            context.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("Build Log", selected))
                            true
                        } else false
                    }
                    .testTag("build_log_output")
            )
        }
    }
}

@Composable
private fun LibrariesDownloadAndTargetSection(
    isComposeMultiplatform: Boolean,
    primaryBuildGradlePath: String,
    declaredLibraries: List<DeclaredLibrary>,
    libraryPresets: List<CatalogLibraryPreset>,
    downloadedCoordinates: Set<String>,
    availableKmpTargets: List<KmpTargetSourceSet>,
    selectedKmpTarget: KmpTargetSourceSet,
    hasVersionCatalogFile: Boolean,
    useVersionCatalogWhenAvailable: Boolean,
    isDownloadingLibrary: Boolean,
    indexedSymbolCount: Int,
    onSelectKmpTarget: (KmpTargetSourceSet) -> Unit,
    onToggleUseVersionCatalog: (Boolean) -> Unit,
    onDownloadAndInstallLibrary: (String, String, String, KmpTargetSourceSet?) -> Unit,
    onSyncGradleDependencies: () -> Unit,
    mavenSearchQuery: String,
    mavenSearchResults: List<MavenSearchArtifact>,
    isSearchingMaven: Boolean,
    onMavenSearchQueryChanged: (String) -> Unit,
    onSearchMaven: () -> Unit,
    availableUpdates: List<DependencyUpdate>,
    isCheckingUpdates: Boolean,
    updatesCheckedOnce: Boolean,
    onCheckUpdates: () -> Unit,
    onApplyUpdate: (DependencyUpdate, String) -> Unit,
    onTextInputFocusChanged: (Boolean) -> Unit
) {
    var customCoordinate by rememberSaveable { mutableStateOf("") }
    var searchFilter by rememberSaveable { mutableStateOf("") }

    val declaredKeys = remember(declaredLibraries) {
        declaredLibraries.map { it.coordinateKey }.toSet()
    }

    Text(
        text = "Librairies Compose & Multiplatform",
        style = MaterialTheme.typography.titleLarge
    )
    Text(
        text = if (isComposeMultiplatform) {
            "Projet Compose Multiplatform · Écriture ciblée dans $primaryBuildGradlePath"
        } else {
            "Projet Jetpack Compose Android · Écriture dans $primaryBuildGradlePath"
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    // Target SourceSet selector when project is Compose Multiplatform
    if (isComposeMultiplatform) {
        Text(
            text = "Cible sourceSet dans build.gradle.kts :",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary
        )
        val targetsToOffer = remember(availableKmpTargets) {
            (availableKmpTargets + listOf(
                KmpTargetSourceSet.COMMON_MAIN,
                KmpTargetSourceSet.ANDROID_MAIN,
                KmpTargetSourceSet.DESKTOP_MAIN,
                KmpTargetSourceSet.IOS_MAIN,
                KmpTargetSourceSet.WASM_JS_MAIN,
                KmpTargetSourceSet.COMMON_TEST
            )).distinct()
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(targetsToOffer, key = { it.name }) { target ->
                FilterChip(
                    selected = selectedKmpTarget == target,
                    onClick = { onSelectKmpTarget(target) },
                    label = {
                        Text(
                            text = target.sourceSetName,
                            maxLines = 1,
                            softWrap = false
                        )
                    },
                    modifier = Modifier
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .testTag("kmp_target_chip_${target.sourceSetName}")
                )
            }
        }
    }

    // Optional libs.versions.toml catalog toggle (single focus stop!)
    if (hasVersionCatalogFile) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .fillMaxWidth()
                .desktopTouchTarget()
                .pointerHoverIcon(PointerIcon.Hand)
                .toggleable(
                    value = useVersionCatalogWhenAvailable,
                    role = Role.Checkbox,
                    onValueChange = onToggleUseVersionCatalog
                )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Checkbox(checked = useVersionCatalogWhenAvailable, onCheckedChange = null)
                Text(
                    text = "Déclarer aussi dans libs.versions.toml",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }

    if (isDownloadingLibrary) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }

    // Custom Maven Coordinate Downloader Card
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Télécharger par coordonnée Maven (Google / Maven Central)",
                style = MaterialTheme.typography.titleMedium
            )
            OutlinedTextField(
                value = customCoordinate,
                onValueChange = { customCoordinate = it },
                singleLine = true,
                placeholder = { Text("group:artifact:version (ex. io.coil-kt.coil3:coil-compose:3.1.0)") },
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .onFocusChanged { onTextInputFocusChanged(it.isFocused) }
                    .testTag("custom_library_coord_input")
            )
            Button(
                onClick = {
                    val parts = customCoordinate.trim().split(':')
                    if (parts.size >= 3) {
                        onDownloadAndInstallLibrary(parts[0], parts[1], parts[2], null)
                        customCoordinate = ""
                    }
                },
                enabled = !isDownloadingLibrary && customCoordinate.count { it == ':' } >= 2,
                shape = CircleShape,
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .desktopTouchTarget()
                    .pointerHoverIcon(PointerIcon.Hand)
                    .testTag("download_custom_library_button")
            ) {
                Text(
                    text = if (isComposeMultiplatform) {
                        "Télécharger & Inscrire (${selectedKmpTarget.sourceSetName})"
                    } else {
                        "Télécharger & Inscrire (dependencies)"
                    },
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }

    // Live Maven repository search (Google Maven + Maven Central)
    OutlinedTextField(
        value = mavenSearchQuery,
        onValueChange = onMavenSearchQueryChanged,
        singleLine = true,
        shape = CircleShape,
        placeholder = { Text("Rechercher dans Maven (ex. coil, material3)...") },
        modifier = Modifier
            .widthIn(max = 480.dp)
            .fillMaxWidth()
            .onFocusChanged { onTextInputFocusChanged(it.isFocused) }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.Enter) {
                    onSearchMaven(); true
                } else false
            }
            .testTag("maven_search_input")
    )
    Button(
        onClick = onSearchMaven,
        enabled = !isSearchingMaven && mavenSearchQuery.isNotBlank(),
        shape = CircleShape,
        modifier = Modifier
            .widthIn(max = 480.dp)
            .desktopTouchTarget()
            .pointerHoverIcon(PointerIcon.Hand)
            .testTag("maven_search_submit_button")
    ) { Text("Rechercher Maven", maxLines = 1, softWrap = false) }
    if (isSearchingMaven) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    mavenSearchResults.forEach { res ->
        val target = if (isComposeMultiplatform) {
            if (res.recommendedTarget == KmpTargetSourceSet.ANDROID_APP) selectedKmpTarget else res.recommendedTarget
        } else KmpTargetSourceSet.ANDROID_APP
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "${res.group}:${res.artifact}:${res.latestVersion}",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${res.repositoryOrigin} · " +
                        if (res.isMultiplatformReady) {
                            "CMP · ${res.recommendedTarget.sourceSetName}" +
                                if (res.supportedTargets.isNotEmpty()) " (${res.supportedTargets.joinToString(", ")})" else ""
                        } else "Android Compose",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                FilledTonalButton(
                    onClick = { onDownloadAndInstallLibrary(res.group, res.artifact, res.latestVersion, target) },
                    enabled = !isDownloadingLibrary,
                    shape = CircleShape,
                    modifier = Modifier
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .testTag("maven_install_${res.artifact}")
                ) { Text("Télécharger & Inscrire", maxLines = 1, softWrap = false) }
                val preview = res.latestPreviewVersion
                if (preview != null) {
                    FilledTonalButton(
                        onClick = { onDownloadAndInstallLibrary(res.group, res.artifact, preview, target) },
                        enabled = !isDownloadingLibrary,
                        shape = CircleShape,
                        modifier = Modifier
                            .desktopTouchTarget()
                            .pointerHoverIcon(PointerIcon.Hand)
                            .testTag("maven_install_preview_${res.artifact}")
                    ) { Text("Préversion $preview", maxLines = 1, softWrap = false) }
                }
            }
        }
    }

    // Filterable Preset Catalog of Jetpack Compose & Compose Multiplatform Libraries
    OutlinedTextField(
        value = searchFilter,
        onValueChange = { searchFilter = it },
        singleLine = true,
        shape = CircleShape,
        placeholder = { Text("Rechercher une librairie Compose / CMP...") },
        modifier = Modifier
            .widthIn(max = 480.dp)
            .fillMaxWidth()
            .onFocusChanged { onTextInputFocusChanged(it.isFocused) }
    )

    val filteredPresets = remember(libraryPresets, searchFilter) {
        libraryPresets.filter { preset ->
            searchFilter.isBlank() ||
                preset.title.contains(searchFilter, ignoreCase = true) ||
                preset.coordinate.contains(searchFilter, ignoreCase = true) ||
                preset.summary.contains(searchFilter, ignoreCase = true)
        }
    }

    filteredPresets.forEach { preset ->
        val coordKey = "${preset.group}:${preset.artifact}"
        val isDeclared = declaredKeys.contains(coordKey)
        val isCached = downloadedCoordinates.any { it.startsWith(coordKey) }
        val effectiveTarget = if (isComposeMultiplatform) {
            selectedKmpTarget
        } else {
            KmpTargetSourceSet.ANDROID_APP
        }

        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (isDeclared) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                }
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = preset.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        Text(
                            text = if (preset.isMultiplatformReady) {
                                "CMP · ${preset.recommendedTarget.sourceSetName}"
                            } else {
                                "Android Compose"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                Text(
                    text = preset.coordinate,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = preset.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isComposeMultiplatform && preset.recommendedTarget != selectedKmpTarget &&
                        preset.recommendedTarget != KmpTargetSourceSet.ANDROID_APP
                    ) {
                        FilledTonalButton(
                            onClick = { onSelectKmpTarget(preset.recommendedTarget) },
                            shape = CircleShape,
                            modifier = Modifier
                                .desktopTouchTarget()
                                .pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Text(
                                text = "Cibler ${preset.recommendedTarget.sourceSetName}",
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.width(4.dp))
                    }

                    FilledTonalButton(
                        onClick = {
                            onDownloadAndInstallLibrary(
                                preset.group,
                                preset.artifact,
                                preset.version,
                                effectiveTarget
                            )
                        },
                        enabled = !isDownloadingLibrary,
                        shape = CircleShape,
                        modifier = Modifier
                            .desktopTouchTarget()
                            .pointerHoverIcon(PointerIcon.Hand)
                            .testTag("install_preset_${preset.artifact}")
                    ) {
                        Text(
                            text = when {
                                isDeclared && isCached -> "Réindexer"
                                isDeclared -> "Télécharger JAR/AAR"
                                isComposeMultiplatform -> "+ ${effectiveTarget.sourceSetName}"
                                else -> "Télécharger & Ajouter"
                            },
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    Text("Mises à jour des dépendances", style = MaterialTheme.typography.titleMedium)
    FilledTonalButton(
        onClick = onCheckUpdates,
        enabled = !isCheckingUpdates,
        shape = CircleShape,
        modifier = Modifier
            .widthIn(max = 480.dp)
            .desktopTouchTarget()
            .pointerHoverIcon(PointerIcon.Hand)
            .testTag("check_updates_button")
    ) { Text("Rechercher les mises à jour", maxLines = 1, softWrap = false) }
    if (isCheckingUpdates) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    if (updatesCheckedOnce && !isCheckingUpdates && availableUpdates.isEmpty()) {
        Text(
            "Toutes les dépendances déclarées sont à jour.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    availableUpdates.forEach { upd ->
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "${upd.group}:${upd.artifact}",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "Version actuelle : ${upd.currentVersion}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                upd.latestStable?.let { v ->
                    FilledTonalButton(
                        onClick = { onApplyUpdate(upd, v) },
                        shape = CircleShape,
                        modifier = Modifier
                            .desktopTouchTarget()
                            .pointerHoverIcon(PointerIcon.Hand)
                            .testTag("update_stable_${upd.artifact}")
                    ) { Text("Mettre à jour → $v", maxLines = 1, softWrap = false) }
                }
                upd.latestPreview?.let { v ->
                    FilledTonalButton(
                        onClick = { onApplyUpdate(upd, v) },
                        shape = CircleShape,
                        modifier = Modifier
                            .desktopTouchTarget()
                            .pointerHoverIcon(PointerIcon.Hand)
                            .testTag("update_preview_${upd.artifact}")
                    ) { Text("Préversion → $v", maxLines = 1, softWrap = false) }
                }
            }
        }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    DeclaredLibrariesSection(
        declaredLibraries = declaredLibraries,
        indexedSymbolCount = indexedSymbolCount,
        onSyncGradleDependencies = onSyncGradleDependencies
    )
}

@Composable
private fun DeclaredLibrariesSection(
    declaredLibraries: List<DeclaredLibrary>,
    indexedSymbolCount: Int,
    onSyncGradleDependencies: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Dépendances Gradle (${declaredLibraries.size})",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = "$indexedSymbolCount symboles disponibles (libs.versions.toml & build.gradle.kts)",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        FilledTonalButton(
            onClick = onSyncGradleDependencies,
            shape = CircleShape,
            modifier = Modifier
                .desktopTouchTarget()
                .pointerHoverIcon(PointerIcon.Hand)
        ) {
            Text("Sync Gradle", maxLines = 1, softWrap = false)
        }
    }

    if (declaredLibraries.isNotEmpty()) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                declaredLibraries.take(12).forEach { lib ->
                    val label = if (!lib.version.isNullOrBlank()) {
                        "${lib.coordinateKey}:${lib.version}"
                    } else {
                        lib.coordinateKey
                    }
                    Text(
                        text = "• $label",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (declaredLibraries.size > 12) {
                    Text(
                        text = "+ ${declaredLibraries.size - 12} autre(s) bibliothèque(s)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun DaemonPairingSection(
    isNetworkOnline: Boolean,
    @Suppress("UNUSED_PARAMETER") daemonConfig: DaemonPairingConfig,
    daemonStatus: DaemonStatus,
    activeProject: WorkspaceProject?,
    @Suppress("UNUSED_PARAMETER") onUpdateDaemonConfig: (DaemonPairingConfig) -> Unit,
    onRefreshDaemonStatus: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onTextInputFocusChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Démon Linux VM (automatique)",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = buildString {
                    append(if (isNetworkOnline) "Réseau actif" else "Mode hors-ligne")
                    append(" · ")
                    append(daemonStatus.transportLabel)
                },
                style = MaterialTheme.typography.labelMedium,
                color = if (daemonStatus.connected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        StudioTooltipIconButton(
            tooltip = "Tester la connexion au démon",
            icon = if (daemonStatus.connected) Icons.Default.CloudDone else Icons.Default.Refresh,
            onClick = onRefreshDaemonStatus
        )
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (daemonStatus.connected) {
                    "Connecté automatiquement (zéro configuration)"
                } else {
                    "Démon hors-ligne"
                },
                style = MaterialTheme.typography.titleSmall,
                color = if (daemonStatus.connected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                }
            )
            Text(
                text = if (daemonStatus.connected) {
                    "La connexion locale au Terminal Linux est active en arrière-plan (architecture ${daemonStatus.vmArch}). Vous pouvez compiler et déployer directement."
                } else {
                    daemonStatus.detailMessage.ifBlank {
                        "Ouvrez le Terminal Linux pour démarrer automatiquement le démon en arrière-plan, puis revenez dans l'application."
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = onRefreshDaemonStatus,
                shape = CircleShape,
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .desktopTouchTarget()
                    .pointerHoverIcon(PointerIcon.Hand)
                    .testTag("daemon_auto_connect_button")
            ) {
                Icon(
                    imageVector = if (daemonStatus.connected) Icons.Default.CloudDone else Icons.Default.Refresh,
                    contentDescription = null
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (daemonStatus.connected) "Démon connecté" else "Reconnecter",
                    maxLines = 1,
                    softWrap = false
                )
            }
            if (!daemonStatus.connected) {
                FilledTonalButton(
                    onClick = { copyDaemonCommandAndOpenTerminal(context, activeProject) },
                    shape = CircleShape,
                    modifier = Modifier
                        .widthIn(max = 480.dp)
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .testTag("daemon_copy_open_terminal_button")
                ) {
                    Text(
                        text = "Ouvrir le Terminal Linux",
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }

    // Inline LinkAnnotation with natural prose lineHeight launching CustomTabsIntent!
    val linkColor = MaterialTheme.colorScheme.primary
    val docsAnnotated = remember(linkColor) {
        buildAnnotatedString {
            append("Documentation officielle : ")
            withLink(
                LinkAnnotation.Url(
                    url = "https://developer.android.com/develop/ui/compose/documentation",
                    linkInteractionListener = { link ->
                        val url = (link as? LinkAnnotation.Url)?.url ?: return@Url
                        runCatching {
                            CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url))
                        }
                    }
                )
            ) {
                withStyle(
                    SpanStyle(
                        color = linkColor,
                        textDecoration = TextDecoration.Underline
                    )
                ) {
                    append("Jetpack Compose & GoogleBook Adaptive Guide")
                }
            }
        }
    }
    Text(
        text = docsAnnotated,
        style = MaterialTheme.typography.bodyMedium
    )
    Spacer(modifier = Modifier.height(8.dp))
}


@Composable
private fun PhysicalDevicesSection(
    devices: List<ConnectedPhysicalDevice>,
    selectedSerial: String?,
    autoHotReload: Boolean,
    isHotReloading: Boolean,
    hotReloadCount: Int,
    lastResult: HotReloadResult?,
    onRefresh: () -> Unit,
    onSelect: (String) -> Unit,
    onPair: (String, String) -> Unit,
    onConnect: (String) -> Unit,
    onToggleAuto: (Boolean) -> Unit,
    onTextInputFocusChanged: (Boolean) -> Unit
) {
    var pairHostPort by rememberSaveable { mutableStateOf("") }
    var pairCode by rememberSaveable { mutableStateOf("") }
    var connectHostPort by rememberSaveable { mutableStateOf("") }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "Appareils physiques (USB & Wi-Fi)",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f)
        )
        FilledTonalButton(
            onClick = onRefresh,
            shape = CircleShape,
            modifier = Modifier.desktopTouchTarget().testTag("refresh_devices_button")
        ) { Text("Actualiser", maxLines = 1, softWrap = false) }
    }
    if (devices.isEmpty()) {
        Text(
            "Aucun appareil détecté. Branchez en USB ou appairez en Wi-Fi.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    devices.forEach { dev ->
        Surface(
            shape = MaterialTheme.shapes.small,
            color = if (dev.serial == selectedSerial) {
                MaterialTheme.colorScheme.secondaryContainer
            } else MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .desktopTouchTarget()
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable { onSelect(dev.serial) }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "${dev.model} · ${dev.transport.name} · ${dev.serial}",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .desktopTouchTarget()
            .pointerHoverIcon(PointerIcon.Hand)
            .toggleable(value = autoHotReload, role = Role.Checkbox, onValueChange = onToggleAuto)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Checkbox(checked = autoHotReload, onCheckedChange = null)
            Text("Apply Changes auto à chaque modification")
        }
    }
    if (isHotReloading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    if (lastResult != null) {
        Text(
            "Apply Changes #$hotReloadCount · ${lastResult.durationMs} ms · ${lastResult.message}",
            style = MaterialTheme.typography.labelMedium,
            color = if (lastResult.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
        )
    }

    OutlinedTextField(
        value = pairHostPort,
        onValueChange = { pairHostPort = it },
        singleLine = true,
        label = { Text("IP:Port d'appairage") },
        modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth()
            .onFocusChanged { onTextInputFocusChanged(it.isFocused) }
    )
    OutlinedTextField(
        value = pairCode,
        onValueChange = { pairCode = it },
        singleLine = true,
        label = { Text("Code à 6 chiffres") },
        modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth()
            .onFocusChanged { onTextInputFocusChanged(it.isFocused) }
    )
    FilledTonalButton(
        onClick = { onPair(pairHostPort, pairCode); pairCode = "" },
        shape = CircleShape,
        modifier = Modifier.widthIn(max = 480.dp).desktopTouchTarget()
    ) { Text("Appairer Wi-Fi", maxLines = 1, softWrap = false) }
    OutlinedTextField(
        value = connectHostPort,
        onValueChange = { connectHostPort = it },
        singleLine = true,
        label = { Text("IP:Port de connexion") },
        modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth()
            .onFocusChanged { onTextInputFocusChanged(it.isFocused) }
    )
    FilledTonalButton(
        onClick = { onConnect(connectHostPort) },
        shape = CircleShape,
        modifier = Modifier.widthIn(max = 480.dp).desktopTouchTarget()
    ) { Text("Connecter Wi-Fi", maxLines = 1, softWrap = false) }
}

private fun copyDaemonCommandAndOpenTerminal(
    context: android.content.Context,
    activeProject: WorkspaceProject?
) {
    val command = DaemonCommandBuilder.buildLaunchCommand(activeProject)
    val cm = context.getSystemService(ClipboardManager::class.java)
    cm?.setPrimaryClip(ClipData.newPlainText("Commande Démon Linux VM", command))
    val candidates = listOf("com.android.virtualization.terminal", "com.android.terminal")
    for (pkg in candidates) {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching {
                context.startActivity(intent)
                return
            }
        }
    }
}
