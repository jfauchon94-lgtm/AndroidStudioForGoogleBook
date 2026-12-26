package com.droid.smallstudio.data

import android.app.Activity
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class StudioWorkspaceRepositoryTest {

    private lateinit var appContext: Context
    private lateinit var repository: StudioWorkspaceRepository

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        repository = StudioWorkspaceRepository(appContext)
    }

    @Test
    fun ensureSeedWorkspaces_createsAuthenticJetpackComposeAndCmpProjects() {
        val projects = repository.ensureSeedWorkspaces()
        assertTrue(projects.size >= 2)

        val jetpackProject = projects.firstOrNull { !it.isComposeMultiplatform }
        val cmpProject = projects.firstOrNull { it.isComposeMultiplatform }
        assertNotNull(jetpackProject)
        assertNotNull(cmpProject)

        val files = repository.listFiles(jetpackProject!!.id)
        assertTrue(files.any { it.relativePath.endsWith(".kt") })
        val firstKt = files.first { it.relativePath.endsWith(".kt") }
        val content = repository.readFile(jetpackProject.id, firstKt.relativePath)
        assertTrue(content.contains("package "))
        assertFalse(content.contains("Lorem Ipsum", ignoreCase = true))
    }

    @Test
    fun fileCrudCopyImportAndSnapshotRoundTrip_persistsBytesInFilesDir() {
        val project = repository.ensureSeedWorkspaces().first()
        repository.writeFile(
            project.id,
            "app/src/main/java/com/noteflow/ui/CustomToolbar.kt",
            "package com.noteflow.ui\n\nclass CustomToolbar\n"
        )
        assertEquals(
            "package com.noteflow.ui\n\nclass CustomToolbar\n",
            repository.readFile(project.id, "app/src/main/java/com/noteflow/ui/CustomToolbar.kt")
        )

        val payload = "package com.dropped\n\n@Composable\nfun DroppedWidget() {}\n".toByteArray()
        val imported = repository.importStreamIntoProject(
            projectId = project.id,
            targetFolder = "app/src/main/java/com/noteflow/dropped",
            displayName = "DroppedWidget.kt",
            input = ByteArrayInputStream(payload)
        )
        assertEquals(payload.size.toLong(), imported.sizeBytes)

        val copiedPath = repository.copyOrMoveFile(
            projectId = project.id,
            sourceRelPath = imported.relativePath,
            targetFolder = "app/src/main/java/com/noteflow/archive",
            move = false
        )
        assertTrue(copiedPath.endsWith("DroppedWidget.kt"))
        assertTrue(repository.readFile(project.id, copiedPath).contains("DroppedWidget"))

        val json = repository.exportWorkspaceSnapshotJson(
            projectId = project.id,
            openTabs = listOf(copiedPath),
            activeFile = copiedPath
        )
        assertTrue(json.isNotBlank())
        val restored = repository.importWorkspaceSnapshotJson(json)
        assertTrue(repository.listFiles(restored.id).any { it.relativePath == copiedPath })
    }

    @Test
    fun sqlitePersistence_storesBuildHistoryAndDaemonPairing() {
        val pairing = DaemonPairingConfig(
            url = "https://127.0.0.1:8443",
            certSha256 = "aa:bb:cc:11:22",
            authToken = "token-xyz",
            remoteProjectRelPath = "SmallAndroidStudio"
        )
        repository.saveDaemonConfig(pairing)
        val loaded = repository.loadDaemonConfig()
        assertEquals("AABBCC1122", loaded.certSha256)
        assertEquals("token-xyz", loaded.authToken)

        val logText = """
            > Task :app:compileDebugKotlin FAILED
            e: file:///workspace/app/src/main/java/MainScreen.kt:28:13 Unresolved reference 'Button'
            w: file:///workspace/app/src/main/java/MainScreen.kt:14:5 Parameter 'modifier' is never used
        """.trimIndent()
        val diags = GradleLogParser.parseDiagnostics(logText)
        assertEquals(2, diags.size)
        assertEquals(BuildSeverity.ERROR, diags[0].severity)
        assertEquals(28, diags[0].line)

        val rowId = repository.recordBuildRun(
            BuildRunRecord(
                projectName = "NoteFlowCompose",
                taskName = "assembleDebug",
                success = false,
                durationMs = 4120L,
                timestampMs = 1700000000000L,
                logOutput = logText,
                diagnostics = diags
            )
        )
        assertTrue(rowId > 0)
        val history = repository.getBuildHistory("NoteFlowCompose")
        assertEquals(1, history.size)
        assertEquals(2, history.first().diagnostics.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun printFile_rejectsNonActivityApplicationContext() {
        repository.printFile(appContext, "NoteItem.kt", "package com.noteflow\nclass NoteItem")
    }

    @Test
    fun printFile_acceptsActivityContext() {
        var receivedActivityContext = false
        val fakePrinter = object : PrintAdapterFactory {
            override fun printKotlinSource(
                context: Context,
                jobTitle: String,
                fileName: String,
                sourceCode: String
            ): Boolean {
                receivedActivityContext = context is Activity
                return receivedActivityContext
            }
        }
        val repoWithSpy = StudioWorkspaceRepository(appContext, fakePrinter)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertTrue(repoWithSpy.printFile(activity, "NoteItem.kt", "package com.noteflow\nclass NoteItem"))
        assertTrue(receivedActivityContext)
    }
}
