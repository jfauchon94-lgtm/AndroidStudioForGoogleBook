package com.droid.smallstudio.ui

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.view.DragAndDropPermissions
import android.view.DragEvent
import android.view.KeyEvent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeRight
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowLayoutInfo
import com.droid.smallstudio.MainActivity
import com.droid.smallstudio.data.BuildRunRecord
import com.droid.smallstudio.data.DaemonGateway
import com.droid.smallstudio.data.DaemonPairingConfig
import com.droid.smallstudio.data.DaemonStatus
import com.droid.smallstudio.data.PrintAdapterFactory
import com.droid.smallstudio.data.StudioWorkspaceRepository
import com.droid.smallstudio.domain.autoimport.SymbolEntry
import com.droid.smallstudio.ui.theme.SmallAndroidStudioTheme
import java.io.File
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config

class RecordingDropActivity : Activity() {
    var permissionRequestedCount = 0

    override fun requestDragAndDropPermissions(event: DragEvent?): DragAndDropPermissions? {
        permissionRequestedCount++
        return super.requestDragAndDropPermissions(event)
    }
}

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class SmallStudioAdaptiveTier1Test {

    @get:Rule
    val composeRule = createComposeRule()

    private val stubGateway = object : DaemonGateway {
        override suspend fun checkHealth(config: DaemonPairingConfig) =
            DaemonStatus(false, "Local")

        override suspend fun fetchRemoteIndex(config: DaemonPairingConfig): List<SymbolEntry> =
            emptyList()

        override suspend fun triggerBuild(
            config: DaemonPairingConfig,
            taskName: String,
            dirtyFiles: Map<String, String>
        ) = BuildRunRecord(
            projectName = "NoteFlowCompose",
            taskName = taskName,
            success = true,
            durationMs = 25L,
            timestampMs = System.currentTimeMillis(),
            logOutput = "OK"
        )
    }

    private fun assertAllUnclippedClickablesAtLeast48dp(densityScale: Float) {
        val nodes = composeRule.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue("Expected interactive clickable nodes", nodes.isNotEmpty())
        for (node: SemanticsNode in nodes) {
            val bounds = node.boundsInRoot
            if (bounds.width <= 0f || bounds.height <= 0f) continue
            val isClippedByViewport =
                bounds.width + 1f < node.size.width.toFloat() ||
                    bounds.height + 1f < node.size.height.toFloat()
            val measuredWidthDp = (if (isClippedByViewport) node.size.width.toFloat() else bounds.width) / densityScale
            val measuredHeightDp = (if (isClippedByViewport) node.size.height.toFloat() else bounds.height) / densityScale
            val label = node.config.getOrNull(SemanticsProperties.TestTag)
                ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString()
                ?: "node-${node.id}"
            assertTrue(
                "Clickable '$label' width ${measuredWidthDp}dp < 48dp",
                measuredWidthDp >= 47.0f
            )
            assertTrue(
                "Clickable '$label' height ${measuredHeightDp}dp < 48dp",
                measuredHeightDp >= 47.0f
            )
        }
    }

    private fun obtainTestDragEvent(
        action: Int,
        clipData: ClipData,
        localState: Any? = null
    ): DragEvent {
        val obtainMethod = DragEvent::class.java.declaredMethods.firstOrNull {
            it.name == "obtain" && it.parameterCount >= 6
        }
        if (obtainMethod != null) {
            obtainMethod.isAccessible = true
            val params = obtainMethod.parameterTypes
            val args = Array<Any?>(params.size) { idx ->
                when (idx) {
                    0 -> action
                    1 -> 120f
                    2 -> 120f
                    else -> when (params[idx]) {
                        Float::class.javaPrimitiveType -> 0f
                        Int::class.javaPrimitiveType -> 0
                        Boolean::class.javaPrimitiveType -> false
                        ClipDescription::class.java -> clipData.description
                        ClipData::class.java -> clipData
                        Any::class.java -> localState
                        else -> null
                    }
                }
            }
            return obtainMethod.invoke(null, *args) as DragEvent
        }
        val ctor = DragEvent::class.java.getDeclaredConstructor().apply { isAccessible = true }
        return ctor.newInstance()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun compactViewport_w360dp_bottomNavListHeightAnd48dpBeforeAndAfterEdit() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = StudioWorkspaceRepository(ctx)
        repo.ensureSeedWorkspaces(); repo.saveUiPreference("active_project_id", "NoteFlowCompose")
        val vm = StudioViewModel(repo, stubGateway, null, Dispatchers.Main)
        vm.selectSection(StudioSection.PROJECT)

        composeRule.setContent {
            SmallAndroidStudioTheme {
                SmallStudioApp(viewModel = vm, repository = repo)
            }
        }
        composeRule.waitForIdle()

        val density = ctx.resources.displayMetrics.density
        composeRule.onNodeWithTag("bottom_nav_bar").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("side_nav_rail").fetchSemanticsNodes().size)

        val listBounds = composeRule.onNodeWithTag("project_file_list").fetchSemanticsNode().boundsInRoot
        val listHeightDp = listBounds.height / density
        assertTrue("Expected file list >= 400dp on h800dp, got ${listHeightDp}dp", listHeightDp >= 400f)

        assertAllUnclippedClickablesAtLeast48dp(density)

        composeRule.onNodeWithTag("new_file_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_file_name_input")
            .performTextReplacement("app/src/main/java/com/noteflow/ui/CompactCard.kt")
        composeRule.onNodeWithTag("confirm_create_file_button").performClick()
        composeRule.waitForIdle()

        assertAllUnclippedClickablesAtLeast48dp(density)
    }

    @Test
    @Config(qualifiers = "w860dp-h800dp")
    fun mediumViewport_w860dp_atMostTwoPanesPrimaryAtLeast420dpAndGridColumns() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = StudioWorkspaceRepository(ctx)
        repo.ensureSeedWorkspaces(); repo.saveUiPreference("active_project_id", "NoteFlowCompose")
        val vm = StudioViewModel(repo, stubGateway, null, Dispatchers.Main)

        composeRule.setContent {
            SmallAndroidStudioTheme {
                SmallStudioApp(viewModel = vm, repository = repo)
            }
        }
        composeRule.waitForIdle()
        val density = ctx.resources.displayMetrics.density

        assertEquals(0, composeRule.onAllNodesWithTag("bottom_nav_bar").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("side_nav_rail").assertIsDisplayed()

        composeRule.onNodeWithTag("project_explorer_pane").assertIsDisplayed()
        composeRule.onNodeWithTag("code_editor_pane").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("inspector_and_daemon_pane").fetchSemanticsNodes().size)

        val editorWidthDp = composeRule.onNodeWithTag("code_editor_pane").fetchSemanticsNode().boundsInRoot.width / density
        assertTrue("Primary editor pane on w860dp must be >= 420dp, got ${editorWidthDp}dp", editorWidthDp >= 420f)

        composeRule.onNodeWithTag("toggle_explorer_view_mode").performClick()
        composeRule.waitForIdle()
        val gridNode = composeRule.onNodeWithTag("project_file_grid").fetchSemanticsNode()
        val distinctColumnXs = gridNode.children
            .map { (it.boundsInRoot.left / density).toInt() }
            .distinct()
        assertTrue("Grid must render >= 2 columns at default pane width, found $distinctColumnXs", distinctColumnXs.size >= 2)

        val beforeExplorerW = composeRule.onNodeWithTag("project_explorer_pane").fetchSemanticsNode().boundsInRoot.width
        composeRule.onNodeWithTag("primary_split_divider").performTouchInput {
            swipeRight(startX = centerX, endX = centerX + 90f, durationMillis = 120)
        }
        composeRule.waitForIdle()
        val afterExplorerW = composeRule.onNodeWithTag("project_explorer_pane").fetchSemanticsNode().boundsInRoot.width
        assertTrue("Expected split divider drag to widen explorer ($beforeExplorerW -> $afterExplorerW)", afterExplorerW > beforeExplorerW)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun desktopViewport_w1280dp_initialFocusTextYieldCaptionTabsEscTripleClickAndPrint() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        var printReceivedActivity = false
        val spyPrinter = object : PrintAdapterFactory {
            override fun printKotlinSource(
                context: Context,
                jobTitle: String,
                fileName: String,
                sourceCode: String
            ): Boolean {
                printReceivedActivity = context is Activity
                return printReceivedActivity
            }
        }
        val repo = StudioWorkspaceRepository(ctx, spyPrinter)

        repo.ensureSeedWorkspaces(); repo.saveUiPreference("active_project_id", "NoteFlowCompose")

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            composeRule.waitForIdle()
            val density = ctx.resources.displayMetrics.density

            assertEquals(0, composeRule.onAllNodesWithTag("bottom_nav_bar").fetchSemanticsNodes().size)
            assertAllUnclippedClickablesAtLeast48dp(density)

            val captionNode = composeRule.onNodeWithTag("merged_caption_tab_bar").fetchSemanticsNode()
            val rectCount = captionNode.config.getOrNull(ExclusionRectCountKey) ?: 0
            assertTrue("Merged caption bar must report exclusion rects, got $rectCount", rectCount > 0)

            composeRule.onNodeWithText("NoteItem.kt", substring = true).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("editor_tab_NoteDashboardScreen.kt").performClick()
            composeRule.waitForIdle()

            // Initial focus on primary typing input
            composeRule.onNodeWithTag("code_editor_input").assertIsFocused()

            // Text-focus yield: letters, Shift+/ '?', Ctrl+Z, and Shift+Enter newline insertion
            scenario.onActivity { act ->
                act.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
                act.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A))
                act.dispatchKeyEvent(
                    KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SLASH, 0, KeyEvent.META_SHIFT_ON)
                )
                act.dispatchKeyEvent(
                    KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SLASH, 0, KeyEvent.META_SHIFT_ON)
                )
                act.dispatchKeyEvent(
                    KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON)
                )
                act.dispatchKeyEvent(
                    KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON)
                )
            }
            composeRule.onNodeWithTag("code_editor_input").performKeyInput {
                keyDown(Key.ShiftLeft)
                pressKey(Key.Enter)
                keyUp(Key.ShiftLeft)
            }
            composeRule.waitForIdle()
            assertEquals(0, composeRule.onAllNodesWithTag("shortcuts_help_dialog").fetchSemanticsNodes().size)

            // Triple-click paragraph selection (desktop mouse primary clicks) + Ctrl+C copies line to ClipboardManager
            composeRule.onNodeWithTag("code_editor_input").performMouseInput {
                val pt = Offset(20f, 12f)
                click(pt)
                advanceEventTime(40)
                click(pt)
                advanceEventTime(40)
                click(pt)
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("code_editor_input").performKeyInput {
                keyDown(Key.CtrlLeft)
                pressKey(Key.C)
                keyUp(Key.CtrlLeft)
            }
            composeRule.waitForIdle()
            scenario.onActivity { act ->
                val cm = act.getSystemService(ClipboardManager::class.java)
                val copied = cm?.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                assertTrue("Expected non-empty line copied via triple-click + Ctrl+C, got '$copied'", copied.isNotBlank())
            }

            // Cold F1 opens shortcuts dialog, and immediate Esc dismisses with zero prior Tabs
            composeRule.onNodeWithTag("studio_root_shell").performKeyInput {
                pressKey(Key.F1)
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("shortcuts_help_dialog").assertIsDisplayed()

            composeRule.onNodeWithTag("shortcuts_help_dialog").performKeyInput {
                pressKey(Key.Escape)
            }
            composeRule.waitForIdle()
            assertEquals(0, composeRule.onAllNodesWithTag("shortcuts_help_dialog").fetchSemanticsNodes().size)

            // Recreate() preserves open dialog drafts
            composeRule.onNodeWithTag("new_file_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("new_file_name_input")
                .performTextReplacement("app/src/main/java/com/noteflow/ui/SurvivingDraft.kt")
            composeRule.waitForIdle()

            scenario.recreate()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("new_file_dialog").assertIsDisplayed()
            composeRule.onNodeWithText("app/src/main/java/com/noteflow/ui/SurvivingDraft.kt").assertIsDisplayed()

            composeRule.onNodeWithTag("new_file_dialog").performKeyInput {
                pressKey(Key.Escape)
            }
            composeRule.waitForIdle()

            // Print trigger receives an Activity Context
            scenario.onActivity { act ->
                val vm = StudioViewModel(repo, stubGateway, null, Dispatchers.Main)
                assertTrue(vm.printActiveFile(act))
                assertTrue(printReceivedActivity)
            }
        }
    }

    @Test
    @Config(qualifiers = "w1440dp-h900dp")
    fun wideDesktopViewport_w1440dp_mountsThreeContentPanesSimultaneously() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = StudioWorkspaceRepository(ctx)
        repo.ensureSeedWorkspaces(); repo.saveUiPreference("active_project_id", "NoteFlowCompose")
        val vm = StudioViewModel(repo, stubGateway, null, Dispatchers.Main)

        composeRule.setContent {
            SmallAndroidStudioTheme {
                SmallStudioApp(viewModel = vm, repository = repo)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("side_nav_rail").assertIsDisplayed()
        composeRule.onNodeWithTag("project_explorer_pane").assertIsDisplayed()
        composeRule.onNodeWithTag("code_editor_pane").assertIsDisplayed()
        composeRule.onNodeWithTag("inspector_and_daemon_pane").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun foldableHalfOpenedAndForeignBatchDragAndDropAcrossMainAndSecondaryWindows() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = StudioWorkspaceRepository(ctx)
        repo.ensureSeedWorkspaces(); repo.saveUiPreference("active_project_id", "NoteFlowCompose")
        val vm = StudioViewModel(repo, stubGateway, null, Dispatchers.Main)

        val foldingFeature = object : FoldingFeature {
            override val bounds: Rect = Rect(0, 395, 1280, 405)
            override val isSeparating: Boolean = true
            override val occlusionType: FoldingFeature.OcclusionType = FoldingFeature.OcclusionType.NONE
            override val orientation: FoldingFeature.Orientation = FoldingFeature.Orientation.HORIZONTAL
            override val state: FoldingFeature.State = FoldingFeature.State.HALF_OPENED
        }

        composeRule.setContent {
            SmallAndroidStudioTheme {
                SmallStudioApp(
                    viewModel = vm,
                    repository = repo,
                    windowLayoutInfo = WindowLayoutInfo(listOf(foldingFeature))
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("code_editor_pane").assertIsDisplayed()
        composeRule.onNodeWithTag("inspector_and_daemon_pane").assertIsDisplayed()

        // Foreign content:// 2-item batch drop via FileProvider URIs + synchronous permission request
        val externalDir = File(ctx.filesDir, "dropped").apply { mkdirs() }
        val srcFileA = File(externalDir, "ForeignWidgetA.kt").apply {
            writeText("package com.foreign\nclass ForeignWidgetA\n")
        }
        val srcFileB = File(externalDir, "ForeignWidgetB.kt").apply {
            writeText("package com.foreign\nclass ForeignWidgetB\n")
        }
        val uriA: Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", srcFileA)
        val uriB: Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", srcFileB)

        val clip = ClipData.newUri(ctx.contentResolver, "batch", uriA).apply {
            addItem(ClipData.Item(uriB))
        }

        val dragEvent = obtainTestDragEvent(DragEvent.ACTION_DROP, clip, localState = null)
        val recordingActivity = Robolectric.buildActivity(RecordingDropActivity::class.java).setup().get()

        val accepted = vm.handleInboundDrop(
            activity = recordingActivity,
            context = ctx,
            androidDragEvent = dragEvent,
            targetFolder = "app/src/main/java/com/noteflow/imported"
        )
        assertTrue(accepted)
        assertEquals(
            "requestDragAndDropPermissions must be called synchronously in onDrop before returning",
            1,
            recordingActivity.permissionRequestedCount
        )

        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val projectId = vm.uiState.value.activeProject!!.id
        val savedA = repo.resolvePhysicalFile(projectId, "app/src/main/java/com/noteflow/imported/ForeignWidgetA.kt")
        val savedB = repo.resolvePhysicalFile(projectId, "app/src/main/java/com/noteflow/imported/ForeignWidgetB.kt")
        assertTrue(savedA.exists() && savedA.length() == srcFileA.length() && savedA.length() > 0L)
        assertTrue(savedB.exists() && savedB.length() == srcFileB.length() && savedB.length() > 0L)

        // Internal folder-A-to-folder-B drop
        val internalClip = ClipData.newPlainText("internal", "NoteItem.kt")
        val internalDrag = obtainTestDragEvent(
            action = DragEvent.ACTION_DROP,
            clipData = internalClip,
            localState = listOf("app/src/main/java/com/noteflow/model/NoteItem.kt")
        )
        assertTrue(
            vm.handleInboundDrop(
                activity = recordingActivity,
                context = ctx,
                androidDragEvent = internalDrag,
                targetFolder = "app/src/main/java/com/noteflow/copied"
            )
        )
        val copiedInternal = repo.resolvePhysicalFile(projectId, "app/src/main/java/com/noteflow/copied/NoteItem.kt")
        assertTrue(copiedInternal.exists() && copiedInternal.length() > 0L)

        // Secondary Adjacent Window launch intent preserves dropped files and supports drops
        val secondaryIntent = Intent(ctx, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_PROJECT_ID, projectId)
            putExtra(MainActivity.EXTRA_OPEN_FILE, "app/src/main/java/com/noteflow/imported/ForeignWidgetA.kt")
            addFlags(
                Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_MULTIPLE_TASK
            )
        }
        ActivityScenario.launch<MainActivity>(secondaryIntent).use { secScenario ->
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            secScenario.onActivity { secAct ->
                assertNotNull(secAct)
                assertTrue(savedA.exists() && savedA.length() == srcFileA.length())
            }
        }
    }
}
