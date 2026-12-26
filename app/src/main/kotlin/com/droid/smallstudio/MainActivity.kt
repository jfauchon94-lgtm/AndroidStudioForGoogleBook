package com.droid.smallstudio

import android.app.assist.AssistContent
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.OutcomeReceiver
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.util.Consumer
import androidx.window.layout.WindowInfoTracker
import com.droid.smallstudio.data.CompiledApkArtifact
import com.droid.smallstudio.data.DefaultNetworkConnectivityObserver
import com.droid.smallstudio.data.HttpsAndSafDaemonGateway
import com.droid.smallstudio.data.StudioWorkspaceRepository
import com.droid.smallstudio.ui.SmallStudioApp
import com.droid.smallstudio.ui.StudioViewModel
import com.droid.smallstudio.ui.theme.SmallAndroidStudioTheme
import java.io.ByteArrayInputStream
import java.io.File
import org.json.JSONObject

class MainActivity : ComponentActivity() {

    private lateinit var repository: StudioWorkspaceRepository

    private val viewModel: StudioViewModel by viewModels {
        StudioViewModel.Factory(
            repository = repository,
            daemonGateway = HttpsAndSafDaemonGateway(
                context = applicationContext,
                safBridgeUriProvider = { viewModelSafBridgeUri() },
                pairingRefresher = {
                    viewModel.uiState.value.activeProject?.id?.let { pid ->
                        repository.tryRefreshDaemonPairingFromSaf(pid)
                    }
                }
            ),
            networkObserver = DefaultNetworkConnectivityObserver(applicationContext)
        )
    }

    private var isFullscreenRequested = false
    private val newIntentListener = Consumer<Intent> { incoming ->
        handleIncomingIntent(incoming)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        repository = StudioWorkspaceRepository(applicationContext)
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }

        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }
        addOnNewIntentListener(newIntentListener)

        setContent {
            val darkTheme = isSystemInDarkTheme()
            LaunchedEffect(darkTheme) {
                configureMergedDesktopCaptionAppearance(darkTheme)
            }

            val windowLayoutInfo by remember(this) {
                WindowInfoTracker.getOrCreate(this).windowLayoutInfo(this)
            }.collectAsState(initial = null)

            var pendingApkExport by remember { mutableStateOf<CompiledApkArtifact?>(null) }

            val openFolderLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocumentTree()
            ) { treeUri: Uri? ->
                if (treeUri != null) {
                    runCatching {
                        contentResolver.takePersistableUriPermission(
                            treeUri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        )
                    }
                    viewModel.importSafFolder(treeUri)
                }
            }

            val importFileLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument()
            ) { docUri: Uri? ->
                if (docUri != null) {
                    val proj = viewModel.uiState.value.activeProject ?: return@rememberLauncherForActivityResult
                    runCatching {
                        contentResolver.openInputStream(docUri)?.use { stream ->
                            val name = docUri.lastPathSegment?.substringAfterLast('/') ?: "ImportedFile.kt"
                            val entry = repository.importStreamIntoProject(
                                projectId = proj.id,
                                targetFolder = "app/src/main/java/com/imported",
                                displayName = name,
                                input = stream
                            )
                            viewModel.selectProject(proj.id)
                            viewModel.openFile(entry.relativePath)
                        }
                    }
                }
            }

            val exportSnapshotLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("application/json")
            ) { destUri: Uri? ->
                if (destUri != null) {
                    val st = viewModel.uiState.value
                    val proj = st.activeProject ?: return@rememberLauncherForActivityResult
                    viewModel.saveDirtyFilesSync()
                    val json = repository.exportWorkspaceSnapshotJson(
                        projectId = proj.id,
                        openTabs = st.openTabs,
                        activeFile = st.activeFilePath
                    )
                    runCatching {
                        contentResolver.openOutputStream(destUri, "wt")?.use { out ->
                            out.write(json.toByteArray(Charsets.UTF_8))
                        }
                    }
                }
            }

            val importSnapshotLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument()
            ) { srcUri: Uri? ->
                if (srcUri != null) {
                    runCatching {
                        val json = contentResolver.openInputStream(srcUri)
                            ?.bufferedReader(Charsets.UTF_8)
                            ?.use { it.readText() }
                            .orEmpty()
                        if (json.isNotBlank()) {
                            val restored = repository.importWorkspaceSnapshotJson(json)
                            viewModel.selectProject(restored.id)
                        }
                    }
                }
            }

            val exportApkLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")
            ) { destUri: Uri? ->
                val apk = pendingApkExport
                if (destUri != null && apk != null) {
                    val srcFile = File(apk.localPath)
                    if (srcFile.exists()) {
                        runCatching {
                            srcFile.inputStream().use { input ->
                                contentResolver.openOutputStream(destUri, "wt")?.use { out ->
                                    input.copyTo(out)
                                }
                            }
                        }
                    }
                }
                pendingApkExport = null
            }

            SmallAndroidStudioTheme(darkTheme = darkTheme) {
                SmallStudioApp(
                    viewModel = viewModel,
                    repository = repository,
                    windowLayoutInfo = windowLayoutInfo,
                    onRequestOpenSafFolder = { openFolderLauncher.launch(null) },
                    onRequestImportSafFile = { importFileLauncher.launch(arrayOf("*/*")) },
                    onRequestExportSnapshotSaf = {
                        val name = viewModel.uiState.value.activeProject?.name ?: "workspace"
                        exportSnapshotLauncher.launch("${name}_snapshot.json")
                    },
                    onRequestImportSnapshotSaf = {
                        importSnapshotLauncher.launch(arrayOf("application/json", "text/*"))
                    },
                    onRequestExportApkSaf = { apk ->
                        pendingApkExport = apk
                        exportApkLauncher.launch(apk.fileName)
                    },
                    onOpenAdjacentWindow = { projectId, filePath ->
                        launchAdjacentEditorWindow(projectId, filePath)
                    },
                    onToggleFullscreen = { toggleDesktopFullscreenMode() }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Auto-reconnect to the Linux VM daemon whenever returning from Terminal!
        viewModel.refreshDaemonConnection()
    }

    override fun onDestroy() {
        removeOnNewIntentListener(newIntentListener)
        super.onDestroy()
    }

    override fun onProvideKeyboardShortcuts(
        data: MutableList<KeyboardShortcutGroup>?,
        menu: Menu?,
        deviceId: Int
    ) {
        val ideGroup = KeyboardShortcutGroup(
            "Android Studio for GoogleBook",
            listOf(
                KeyboardShortcutInfo("Ouvrir un dossier projet", KeyEvent.KEYCODE_O, KeyEvent.META_CTRL_ON),
                KeyboardShortcutInfo("Vérifier / importer sous le curseur", KeyEvent.KEYCODE_ENTER, KeyEvent.META_ALT_ON),
                KeyboardShortcutInfo("Optimiser les imports", KeyEvent.KEYCODE_O, KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON),
                KeyboardShortcutInfo("Synchroniser Gradle (libs.versions.toml)", KeyEvent.KEYCODE_F6, 0),
                KeyboardShortcutInfo("Enregistrer le projet", KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON),
                KeyboardShortcutInfo("Compiler et déployer l'APK", KeyEvent.KEYCODE_F5, 0),
                KeyboardShortcutInfo("Apply Changes (sans redémarrage)", KeyEvent.KEYCODE_F10, 0),
                KeyboardShortcutInfo("Redémarrer l'activité", KeyEvent.KEYCODE_F10, KeyEvent.META_CTRL_ON),
                KeyboardShortcutInfo("Exécuter les tests JVM", KeyEvent.KEYCODE_F9, 0),
                KeyboardShortcutInfo("Aide raccourcis clavier", KeyEvent.KEYCODE_F1, 0)
            )
        )
        data?.add(ideGroup)
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
    }

    override fun onProvideAssistContent(outContent: AssistContent?) {
        super.onProvideAssistContent(outContent)
        if (outContent == null) return
        val state = viewModel.uiState.value
        val projName = state.activeProject?.name ?: "Aucun projet"
        val file = state.activeFilePath ?: ""
        outContent.webUri = Uri.parse("https://smallstudio.droid.app/workspace/$projName")
        outContent.structuredData = JSONObject().apply {
            put("@context", "https://schema.org")
            put("@type", "SoftwareSourceCode")
            put("name", "$projName/$file")
            put("programmingLanguage", "Kotlin")
        }.toString()
    }

    private fun configureMergedDesktopCaptionAppearance(isDarkTheme: Boolean) {
        if (Build.VERSION.SDK_INT >= 35) {
            val controller = window.insetsController ?: return
            controller.setSystemBarsAppearance(
                WindowInsetsController.APPEARANCE_TRANSPARENT_CAPTION_BAR_BACKGROUND,
                WindowInsetsController.APPEARANCE_TRANSPARENT_CAPTION_BAR_BACKGROUND
            )
            val lightFlag = if (!isDarkTheme) {
                WindowInsetsController.APPEARANCE_LIGHT_CAPTION_BARS
            } else {
                0
            }
            controller.setSystemBarsAppearance(
                lightFlag,
                WindowInsetsController.APPEARANCE_LIGHT_CAPTION_BARS
            )
        }
    }

    private fun toggleDesktopFullscreenMode() {
        isFullscreenRequested = !isFullscreenRequested
        if (Build.VERSION.SDK_INT >= 35) {
            val request = if (isFullscreenRequested) {
                FULLSCREEN_MODE_REQUEST_ENTER
            } else {
                FULLSCREEN_MODE_REQUEST_EXIT
            }
            requestFullscreenMode(request, object : OutcomeReceiver<Void, Throwable> {
                override fun onResult(result: Void?) {}
                override fun onError(error: Throwable) {}
            })
        }
    }

    private fun launchAdjacentEditorWindow(projectId: String, filePath: String) {
        val adjacentIntent = Intent(this, MainActivity::class.java).apply {
            putExtra(EXTRA_PROJECT_ID, projectId)
            putExtra(EXTRA_OPEN_FILE, filePath)
            addFlags(
                Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_MULTIPLE_TASK
            )
        }
        startActivity(adjacentIntent)
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        if (incoming == null) return
        val explicitProj = incoming.getStringExtra(EXTRA_PROJECT_ID)
        val explicitFile = incoming.getStringExtra(EXTRA_OPEN_FILE)
        if (!explicitProj.isNullOrBlank()) {
            viewModel.initializeWorkspace(explicitProj, explicitFile)
            return
        }

        when (incoming.action) {
            Intent.ACTION_SEND -> {
                val sharedCode = incoming.getStringExtra(Intent.EXTRA_TEXT)
                if (!sharedCode.isNullOrBlank()) {
                    val proj = viewModel.uiState.value.activeProject ?: return
                    val entry = repository.importStreamIntoProject(
                        projectId = proj.id,
                        targetFolder = "app/src/main/java/com/shared",
                        displayName = "SharedSnippet_${System.currentTimeMillis()}.kt",
                        input = ByteArrayInputStream(sharedCode.toByteArray(Charsets.UTF_8))
                    )
                    viewModel.selectProject(proj.id)
                    viewModel.openFile(entry.relativePath)
                }
            }
            Intent.ACTION_VIEW -> {
                val uri = incoming.data ?: return
                if (uri.scheme == "content") {
                    val proj = viewModel.uiState.value.activeProject ?: return
                    runCatching {
                        contentResolver.openInputStream(uri)?.use { stream ->
                            val name = uri.lastPathSegment?.substringAfterLast('/') ?: "ExternalView.kt"
                            val entry = repository.importStreamIntoProject(
                                projectId = proj.id,
                                targetFolder = "app/src/main/java/com/external",
                                displayName = name,
                                input = stream
                            )
                            viewModel.selectProject(proj.id)
                            viewModel.openFile(entry.relativePath)
                        }
                    }
                }
            }
        }
    }

    private fun viewModelSafBridgeUri(): String? {
        val activeSaf = runCatching { viewModel.uiState.value.activeProject?.safTreeUri }.getOrNull()
        if (!activeSaf.isNullOrBlank()) return activeSaf
        return if (::repository.isInitialized) {
            repository.listProjects()
                .firstOrNull { !it.safTreeUri.isNullOrBlank() }
                ?.safTreeUri
        } else null
    }

    companion object {
        const val EXTRA_PROJECT_ID = "com.droid.smallstudio.EXTRA_PROJECT_ID"
        const val EXTRA_OPEN_FILE = "com.droid.smallstudio.EXTRA_OPEN_FILE"
    }
}
