package com.droid.smallstudio.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.droid.smallstudio.data.BuildDiagnostic
import com.droid.smallstudio.data.BuildRunRecord
import com.droid.smallstudio.data.BuildSeverity
import com.droid.smallstudio.data.CompiledApkArtifact
import com.droid.smallstudio.data.DaemonGateway
import com.droid.smallstudio.data.DaemonPairingConfig
import com.droid.smallstudio.data.DaemonStatus
import com.droid.smallstudio.data.MavenArtifactFetcher
import com.droid.smallstudio.data.MavenLibraryManager
import com.droid.smallstudio.data.StudioWorkspaceRepository
import com.droid.smallstudio.domain.autoimport.KmpTargetSourceSet
import com.droid.smallstudio.domain.autoimport.SymbolEntry
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class StudioViewModelTest {

    private lateinit var context: Context
    private lateinit var repository: StudioWorkspaceRepository
    private lateinit var viewModel: StudioViewModel

    private val fakeGateway = object : DaemonGateway {
        override suspend fun checkHealth(config: DaemonPairingConfig): DaemonStatus {
            return DaemonStatus(
                connected = true,
                transportLabel = "HTTPS TLS 1.2+",
                vmArch = "aarch64",
                lowMemoryGuard = true
            )
        }

        override suspend fun fetchRemoteIndex(config: DaemonPairingConfig): List<SymbolEntry> = emptyList()

        override suspend fun triggerBuild(
            config: DaemonPairingConfig,
            taskName: String,
            dirtyFiles: Map<String, String>
        ): BuildRunRecord {
            return BuildRunRecord(
                projectName = "NoteFlowCompose",
                taskName = taskName,
                success = true,
                durationMs = 1850L,
                timestampMs = System.currentTimeMillis(),
                logOutput = "BUILD SUCCESSFUL in 1s",
                diagnostics = listOf(
                    BuildDiagnostic(
                        severity = BuildSeverity.WARNING,
                        file = "app/src/main/java/com/noteflow/model/NoteItem.kt",
                        line = 3,
                        column = 1,
                        message = "Unused enum entry"
                    )
                ),
                apk = CompiledApkArtifact(
                    fileName = "NoteFlowCompose-debug.apk",
                    localPath = "/tmp/NoteFlowCompose-debug.apk",
                    sizeBytes = 4_200_000L,
                    sha256 = "ABCDEF0123456789",
                    builtAtEpochMs = System.currentTimeMillis()
                )
            )
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        repository = StudioWorkspaceRepository(context)
        repository.ensureSeedWorkspaces()
        repository.saveUiPreference("active_project_id", "NoteFlowCompose")
        viewModel = StudioViewModel(
            repository = repository,
            daemonGateway = fakeGateway,
            networkObserver = null,
            ioDispatcher = Dispatchers.Main
        )
    }

    @Test
    fun onEditorCodeChanged_suggestsAndAppliesAutoImportFromProjectAndCompose() {
        val initialFile = viewModel.uiState.value.activeFilePath
        assertNotNull(initialFile)

        val draft = """
            package com.noteflow.feature

            fun render() {
                LazyCol
        """.trimIndent()
        viewModel.onEditorCodeChanged(draft, draft.length)

        val suggestions = viewModel.uiState.value.completionSuggestions
        assertTrue(suggestions.any { it.fqcn == "androidx.compose.foundation.lazy.LazyColumn" })

        val lazyColSym = suggestions.first { it.simpleName == "LazyColumn" }
        val (updatedText, _) = viewModel.applyCompletionSuggestion(lazyColSym, draft.length)
        assertTrue(updatedText.contains("import androidx.compose.foundation.lazy.LazyColumn"))
        assertTrue(updatedText.contains("LazyColumn"))
    }

    @Test
    fun multiSelectCtrlAndShift_andBuildAndDeployFlow_updatesHistoryAndJumpsToDiagnostic() {
        val allPaths = viewModel.uiState.value.files.map { it.relativePath }
        assertTrue(allPaths.size >= 3)

        viewModel.openFile(allPaths[0])
        viewModel.openFile(allPaths[2], shiftHeld = true)
        assertEquals(3, viewModel.uiState.value.selectedFilePaths.size)

        viewModel.openFile(allPaths[1], ctrlHeld = true)
        assertEquals(2, viewModel.uiState.value.selectedFilePaths.size)

        viewModel.runBuildAndDeploy("assembleDebug")
        // Advance Robolectric main looper
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val latest = viewModel.uiState.value.latestBuild
        assertNotNull(latest)
        assertTrue(latest!!.success)
        assertEquals("NoteFlowCompose-debug.apk", latest.apk?.fileName)

        viewModel.jumpToDiagnostic(latest.diagnostics.first())
        assertTrue(viewModel.uiState.value.activeFilePath!!.endsWith("NoteItem.kt"))
        assertEquals(3, viewModel.uiState.value.jumpToLineRequest)
    }

    @Test
    fun assetCatalogAndCursorAltEnter_resolvesAllLibsVersionsTomlComponentsMethodsAndProperties() {
        // Seeded NoteFlowCompose has gradle/libs.versions.toml + app/build.gradle.kts;
        // AssetLibrarySymbolCatalog resolves thousands of real bytecode symbols from gradle_catalog_index.json.gz!
        assertTrue(
            "Expected >= 2000 bytecode symbols from declared libs.versions.toml libraries, got ${viewModel.uiState.value.indexedSymbolCount}",
            viewModel.uiState.value.indexedSymbolCount >= 2000
        )
        assertTrue(viewModel.uiState.value.declaredLibraries.any { it.coordinateKey == "androidx.window:window" })

        val code = """
            package com.noteflow.feature

            import java.util.Date

            fun buildFeature(tracker: WindowInfoTracker) {
                HorizontalPager()
                Modifier.animateContentSize()
            }
        """.trimIndent()
        viewModel.onEditorCodeChanged(code, 0)

        // 1. Alt+Enter under cursor on "HorizontalPager" (Compose 1.13+ Foundation Pager component)
        val pagerOffset = viewModel.uiState.value.activeEditorCode.indexOf("HorizontalPager") + 3
        viewModel.checkImportAtCursorOrFile(pagerOffset)
        assertTrue(
            viewModel.uiState.value.activeEditorCode.contains("import androidx.compose.foundation.pager.HorizontalPager")
        )

        // 2. Alt+Enter under cursor on "WindowInfoTracker" (androidx.window declared in libs.versions.toml)
        val windowOffset = viewModel.uiState.value.activeEditorCode.indexOf("WindowInfoTracker") + 3
        viewModel.checkImportAtCursorOrFile(windowOffset)
        assertTrue(
            viewModel.uiState.value.activeEditorCode.contains("import androidx.window.layout.WindowInfoTracker")
        )

        // 3. Alt+Enter under cursor on ".animateContentSize()" extension method
        val animOffset = viewModel.uiState.value.activeEditorCode.indexOf("animateContentSize") + 5
        viewModel.checkImportAtCursorOrFile(animOffset)
        assertTrue(
            viewModel.uiState.value.activeEditorCode.contains("import androidx.compose.animation.animateContentSize")
        )

        // 4. Ctrl+Alt+O removes unused java.util.Date while keeping used imports
        viewModel.optimizeImportsOnly()
        assertTrue(!viewModel.uiState.value.activeEditorCode.contains("import java.util.Date"))
        assertTrue(viewModel.uiState.value.activeEditorCode.contains("import androidx.window.layout.WindowInfoTracker"))
    }

    @Test
    fun downloadAndInstallLibrary_inComposeMultiplatformProject_writesToMatchingTargetAndIndexes() {
        val fakeMavenFetcher = object : MavenArtifactFetcher {
            override suspend fun fetchArtifactArchive(
                group: String,
                artifact: String,
                version: String,
                destDir: File
            ): File {
                destDir.mkdirs()
                val jar = File(destDir, "$artifact-$version.jar")
                val pool = listOf(
                    "io/ktor/client/engine/okhttp/OkHttp",
                    "java/lang/Object"
                )
                val baos = ByteArrayOutputStream()
                val out = DataOutputStream(baos)
                out.writeInt(0xCAFEBABE.toInt())
                out.writeShort(0)
                out.writeShort(61)
                out.writeShort(pool.size + 3)
                for (s in pool) {
                    val b = s.toByteArray(Charsets.UTF_8)
                    out.writeByte(1); out.writeShort(b.size); out.write(b)
                }
                out.writeByte(7); out.writeShort(1)
                out.writeByte(7); out.writeShort(2)
                out.writeShort(0x0011)
                out.writeShort(3)
                out.writeShort(4)
                out.writeShort(0)
                out.writeShort(0)
                out.writeShort(0)
                out.writeShort(0)
                out.flush()
                ZipOutputStream(jar.outputStream()).use { zos ->
                    zos.putNextEntry(ZipEntry("io/ktor/client/engine/okhttp/OkHttp.class"))
                    zos.write(baos.toByteArray())
                    zos.closeEntry()
                }
                return jar
            }
        }

        val repoWithFakeMaven = StudioWorkspaceRepository(
            context = context,
            mavenLibraryManager = MavenLibraryManager(context, fakeMavenFetcher, Dispatchers.Main)
        )
        val cmpVm = StudioViewModel(
            repository = repoWithFakeMaven,
            daemonGateway = fakeGateway,
            networkObserver = null,
            ioDispatcher = Dispatchers.Main
        )

        // Switch to the Compose Multiplatform project ("WeatherKmpStudio")
        cmpVm.selectProject("WeatherKmpStudio")
        assertTrue(cmpVm.uiState.value.isComposeMultiplatform)

        // Download & install io.ktor:ktor-client-okhttp:3.0.3 specifically targeting desktopMain!
        cmpVm.downloadAndInstallLibrary(
            group = "io.ktor",
            artifact = "ktor-client-okhttp",
            version = "3.0.3",
            targetOverride = KmpTargetSourceSet.DESKTOP_MAIN
        )
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val updatedCmpGradle = repoWithFakeMaven.readFile("WeatherKmpStudio", "composeApp/build.gradle.kts")
        assertTrue("Expected desktopMain target block in composeApp/build.gradle.kts", updatedCmpGradle.contains("desktopMain"))
        assertTrue(
            "Expected ktor-client-okhttp dependency written to composeApp/build.gradle.kts",
            updatedCmpGradle.contains("io.ktor:ktor-client-okhttp:3.0.3")
        )

        // Verify newly downloaded OkHttp class is immediately indexed for Alt+Enter auto-import!
        val draft = """
            package com.weatherkmp.network

            fun createEngine() = OkHttp
        """.trimIndent()
        cmpVm.onEditorCodeChanged(draft, 0)
        val okHttpOffset = cmpVm.uiState.value.activeEditorCode.indexOf("OkHttp") + 2
        cmpVm.checkImportAtCursorOrFile(okHttpOffset)
        assertTrue(
            cmpVm.uiState.value.activeEditorCode.contains("import io.ktor.client.engine.okhttp.OkHttp")
        )
    }
}
