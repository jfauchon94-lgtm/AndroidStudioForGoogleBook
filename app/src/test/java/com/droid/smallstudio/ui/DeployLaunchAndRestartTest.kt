package com.droid.smallstudio.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.droid.smallstudio.data.BuildRunRecord
import com.droid.smallstudio.data.CompiledApkArtifact
import com.droid.smallstudio.data.ConnectedPhysicalDevice
import com.droid.smallstudio.data.DaemonGateway
import com.droid.smallstudio.data.DaemonCommandBuilder
import com.droid.smallstudio.data.DaemonPairingConfig
import com.droid.smallstudio.data.DaemonStatus
import com.droid.smallstudio.data.DeployTargetMode
import com.droid.smallstudio.data.DeviceTransportType
import com.droid.smallstudio.data.HotReloadResult
import com.droid.smallstudio.data.LocalDeployOutcome
import com.droid.smallstudio.data.LocalGoogleBookDeployer
import com.droid.smallstudio.data.StudioWorkspaceRepository
import com.droid.smallstudio.data.WorkspaceProject
import com.droid.smallstudio.domain.autoimport.SymbolEntry
import java.io.File
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class DeployLaunchAndRestartTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun reopeningProject_opensLastOpenedFileForThatProject() {
        val repo = StudioWorkspaceRepository(context)
        repo.ensureSeedWorkspaces()
        val gateway = FakeDeployGateway(File(context.cacheDir, "dummy.apk").apply { writeText("APK") })
        val vm = StudioViewModel(repo, gateway, null, Dispatchers.Main)

        vm.selectProject("NoteFlowCompose")
        val targetFile = vm.uiState.value.files.first { it.relativePath.endsWith("NoteItem.kt") }.relativePath
        vm.openFile(targetFile)
        assertEquals(targetFile, vm.uiState.value.activeFilePath)

        // Switch to another project, then switch back -> NoteItem.kt is restored!
        vm.selectProject("WeatherKmpStudio")
        vm.selectProject("NoteFlowCompose")
        assertEquals(targetFile, vm.uiState.value.activeFilePath)

        // Recreate ViewModel -> NoteItem.kt is still restored!
        val recreatedVm = StudioViewModel(repo, gateway, null, Dispatchers.Main)
        assertEquals(targetFile, recreatedVm.uiState.value.activeFilePath)
    }

    @Test
    fun runHotReloadAndRestartActivity_deployAndLaunchOnBothGoogleBookAndConnectedDevice() {
        val fakeApkFile = File(context.cacheDir, "NoteFlowCompose-debug.apk").apply {
            writeText("FAKE_APK_BYTES")
        }
        val spyLocalDeployer = SpyLocalGoogleBookDeployer()
        val repo = StudioWorkspaceRepository(
            context = context,
            localDeployer = spyLocalDeployer
        )
        repo.ensureSeedWorkspaces()
        repo.saveUiPreference("active_project_id", "NoteFlowCompose")

        val gateway = FakeDeployGateway(fakeApkFile)
        val vm = StudioViewModel(
            repository = repo,
            daemonGateway = gateway,
            networkObserver = null,
            ioDispatcher = Dispatchers.Main,
            hotReloadDebounceMs = 0L
        )
        vm.refreshConnectedDevices()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        // 1. Click Run (assembleDebug) -> deploys & launches on GoogleBook AND connected phone
        vm.runBuildAndDeploy("assembleDebug")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, spyLocalDeployer.installCalls)
        assertNotNull(spyLocalDeployer.lastPackageId)
        assertEquals(fakeApkFile.absolutePath, spyLocalDeployer.lastApkPath)
        assertEquals(1, gateway.hotReloadCalls)
        assertEquals("R5CW90ABCDE", gateway.lastHotReloadSerial)

        // 2. Click Hot Reload -> deploys & launches on GoogleBook AND connected phone
        vm.triggerHotReloadNow()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(2, spyLocalDeployer.installCalls)
        assertEquals(2, gateway.hotReloadCalls)

        // 2b. Zero-reinstall CODE_INJECTION mode (F10) -> injects DEX patch WITHOUT reinstalling APK
        val fakePatch = File(context.cacheDir, "hotreload-patch.zip").apply { writeBytes(ByteArray(2048)) }
        gateway.nextInjectionPatch = fakePatch
        vm.triggerHotReloadNow()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(2, spyLocalDeployer.installCalls) // NOT incremented!
        assertEquals(1, spyLocalDeployer.injectCalls)  // Code injected directly!
        gateway.nextInjectionPatch = null

        // 3. Click Restart Activity -> restarts activity on GoogleBook AND connected phone
        vm.restartActivityNow()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, spyLocalDeployer.restartCalls)
        assertEquals(1, gateway.restartCalls)
        assertEquals("R5CW90ABCDE", gateway.lastRestartSerial)

        // 4. DeployTargetMode.GOOGLEBOOK_ONLY -> Run & Restart only touch GoogleBook (0 remote ADB calls)
        vm.setDeployTargetMode(DeployTargetMode.GOOGLEBOOK_ONLY)
        val beforeRemoteHr = gateway.hotReloadCalls
        val beforeRemoteRestart = gateway.restartCalls
        vm.runBuildAndDeploy("assembleDebug")
        vm.restartActivityNow()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(3, spyLocalDeployer.installCalls)
        assertEquals(2, spyLocalDeployer.restartCalls)
        assertEquals(beforeRemoteHr, gateway.hotReloadCalls)
        assertEquals(beforeRemoteRestart, gateway.restartCalls)

        // 5. DeployTargetMode.PHYSICAL_DEVICE_ONLY -> Run & Restart only touch USB/Wi-Fi (0 local GoogleBook calls)
        vm.setDeployTargetMode(DeployTargetMode.PHYSICAL_DEVICE_ONLY)
        val beforeLocalInstalls = spyLocalDeployer.installCalls
        val beforeLocalRestarts = spyLocalDeployer.restartCalls
        vm.runBuildAndDeploy("assembleDebug")
        vm.restartActivityNow()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(beforeLocalInstalls, spyLocalDeployer.installCalls)
        assertEquals(beforeLocalRestarts, spyLocalDeployer.restartCalls)
        assertEquals(beforeRemoteHr + 1, gateway.hotReloadCalls)
        assertEquals(beforeRemoteRestart + 1, gateway.restartCalls)
    }

    @Test
    fun daemonCommandBuilder_resolvesSafProjectFolderAndBuildsCdStartCommand() {
        val safProject = WorkspaceProject(
            id = "MonProjet",
            name = "MonProjet",
            rootDirPath = "/data/user/10/com.droid.smallstudio/files/workspaces/MonProjet",
            safTreeUri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FMonProjet"
        )
        val cmd = DaemonCommandBuilder.buildLaunchCommand(safProject)
        assertEquals(
            "cd \"/mnt/shared/Documents/MonProjet\" && /mnt/shared/Documents/EchoProtocol/SmallAndroidStudio/daemon/start_daemon.sh \"/mnt/shared/Documents/MonProjet\"",
            cmd
        )
    }

    private class SpyLocalGoogleBookDeployer : LocalGoogleBookDeployer {
        var installCalls = 0
        var restartCalls = 0
        var injectCalls = 0
        var lastApkPath: String? = null
        var lastPackageId: String? = null

        override fun installAndLaunchApk(
            apkFile: File,
            targetPackageId: String?,
            onStatusUpdate: (String) -> Unit
        ): LocalDeployOutcome {
            installCalls++
            lastApkPath = apkFile.absolutePath
            lastPackageId = targetPackageId
            onStatusUpdate("Déployé et lancé sur GoogleBook ($targetPackageId).")
            return LocalDeployOutcome(
                started = true,
                launched = true,
                packageId = targetPackageId,
                message = "Déployé sur GoogleBook ($targetPackageId)"
            )
        }

        override fun restartInstalledActivity(targetPackageId: String?): LocalDeployOutcome {
            restartCalls++
            lastPackageId = targetPackageId
            return LocalDeployOutcome(
                started = true,
                launched = true,
                packageId = targetPackageId,
                message = "Activité redémarrée sur GoogleBook ($targetPackageId)"
            )
        }

        override fun injectCodePatchLocally(
            patchFile: File,
            targetPackageId: String?,
            reloadSequence: Int
        ): LocalDeployOutcome {
            injectCalls++
            lastPackageId = targetPackageId
            return LocalDeployOutcome(
                started = true,
                launched = true,
                packageId = targetPackageId,
                message = "Code injecté sans réinstallation ($targetPackageId)"
            )
        }
    }

    private class FakeDeployGateway(private val apkFile: File) : DaemonGateway {
        var hotReloadCalls = 0
        var lastHotReloadSerial: String? = null
        var restartCalls = 0
        var lastRestartSerial: String? = null
        var nextInjectionPatch: File? = null

        override suspend fun checkHealth(config: DaemonPairingConfig) =
            DaemonStatus(true, "HTTPS TLS 1.2+")

        override suspend fun fetchRemoteIndex(config: DaemonPairingConfig): List<SymbolEntry> =
            emptyList()

        override suspend fun listConnectedDevices(config: DaemonPairingConfig): List<ConnectedPhysicalDevice> =
            listOf(
                ConnectedPhysicalDevice("R5CW90ABCDE", "Pixel 9", "device", DeviceTransportType.USB)
            )

        override suspend fun triggerBuild(
            config: DaemonPairingConfig,
            taskName: String,
            dirtyFiles: Map<String, String>
        ) = BuildRunRecord(
            projectName = "NoteFlowCompose",
            taskName = taskName,
            success = true,
            durationMs = 150L,
            timestampMs = 0L,
            logOutput = "BUILD SUCCESSFUL",
            apk = CompiledApkArtifact(
                fileName = apkFile.name,
                localPath = apkFile.absolutePath,
                sizeBytes = apkFile.length(),
                sha256 = "ABC123",
                builtAtEpochMs = 0L
            )
        )

        override suspend fun triggerHotReload(
            config: DaemonPairingConfig,
            deviceSerial: String,
            dirtyFiles: Map<String, String>
        ): HotReloadResult {
            hotReloadCalls++
            lastHotReloadSerial = deviceSerial
            val patch = nextInjectionPatch
            return if (patch != null) {
                HotReloadResult(
                    success = true,
                    deviceSerial = deviceSerial,
                    transport = DeviceTransportType.USB,
                    durationMs = 120L,
                    reloadSequence = hotReloadCalls,
                    message = "Code injecté #$hotReloadCalls sans réinstallation",
                    apk = null,
                    injectionMode = "CODE_INJECTION",
                    injectedBytes = patch.length(),
                    patchLocalPath = patch.absolutePath
                )
            } else {
                HotReloadResult(
                    success = true,
                    deviceSerial = deviceSerial,
                    transport = DeviceTransportType.USB,
                    durationMs = 180L,
                    reloadSequence = hotReloadCalls,
                    message = "Hot Reload #$hotReloadCalls sur $deviceSerial",
                    apk = CompiledApkArtifact(
                        fileName = apkFile.name,
                        localPath = apkFile.absolutePath,
                        sizeBytes = apkFile.length(),
                        sha256 = "ABC123",
                        builtAtEpochMs = 0L
                    ),
                    injectionMode = "FULL_INSTALL"
                )
            }
        }

        override suspend fun restartRemoteActivity(
            config: DaemonPairingConfig,
            deviceSerial: String
        ): Pair<Boolean, String> {
            restartCalls++
            lastRestartSerial = deviceSerial
            return true to "Activité redémarrée sur $deviceSerial"
        }
    }
}
