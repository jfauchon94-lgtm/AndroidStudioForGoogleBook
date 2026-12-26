package com.droid.smallstudio.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.droid.smallstudio.data.BuildRunRecord
import com.droid.smallstudio.data.ConnectedPhysicalDevice
import com.droid.smallstudio.data.DaemonGateway
import com.droid.smallstudio.data.DaemonPairingConfig
import com.droid.smallstudio.data.DaemonStatus
import com.droid.smallstudio.data.DefaultHttpsMavenRepositorySearchProvider
import com.droid.smallstudio.data.DeviceTransportType
import com.droid.smallstudio.data.HotReloadResult
import com.droid.smallstudio.data.MavenLibraryManager
import com.droid.smallstudio.data.MavenRepositorySearchProvider
import com.droid.smallstudio.data.MavenSearchArtifact
import com.droid.smallstudio.data.StudioWorkspaceRepository
import com.droid.smallstudio.domain.autoimport.KmpTargetSourceSet
import com.droid.smallstudio.domain.autoimport.SymbolEntry
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class MavenSearchWelcomeAndHotReloadTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun firstLaunch_hasZeroExistingProjects_andCloseProjectReturnsToWelcomeScreen() {
        val repo = StudioWorkspaceRepository(context)
        val vm = StudioViewModel(repo, FakeHotReloadGateway(), null, Dispatchers.Main)

        // 1. On first launch, zero pre-existing projects and activeProject is null!
        assertTrue(
            "Expected no pre-existing projects on first launch, got ${vm.uiState.value.projects}",
            vm.uiState.value.projects.isEmpty()
        )
        assertNull("Expected activeProject to be null on first launch", vm.uiState.value.activeProject)

        // 2. User creates a project -> activeProject becomes non-null
        vm.createNewProject("MyFirstComposeApp", isCmp = false)
        assertNotNull(vm.uiState.value.activeProject)
        assertEquals("MyFirstComposeApp", vm.uiState.value.activeProject?.name)
        assertTrue(vm.uiState.value.openTabs.isNotEmpty())

        // 3. User closes the active project -> returns to Welcome Screen (activeProject == null, openTabs empty)
        // while keeping MyFirstComposeApp in Recent Projects list
        vm.closeActiveProject()
        assertNull("Expected activeProject == null after closing project", vm.uiState.value.activeProject)
        assertTrue(vm.uiState.value.openTabs.isEmpty())
        assertNull(vm.uiState.value.activeFilePath)
        assertEquals(1, vm.uiState.value.projects.size)

        // 4. Re-initializing ViewModel after closing keeps Welcome Screen open (does not reopen closed project unprompted)
        val recreatedVm = StudioViewModel(repo, FakeHotReloadGateway(), null, Dispatchers.Main)
        assertNull(recreatedVm.uiState.value.activeProject)
        assertEquals(1, recreatedVm.uiState.value.projects.size)
    }

    @Test
    fun mavenSearch_parsesGoogleMavenXmlAndMavenCentralSolrJsonAndUpdatesUiState() {
        val sampleGoogleXml = """
            <?xml version='1.0' encoding='UTF-8'?>
            <androidx.compose.material3>
              <material3 versions="1.2.0,1.3.1,1.4.0"/>
              <material3-adaptive-navigation-suite versions="1.3.0,1.4.0"/>
            </androidx.compose.material3>
        """.trimIndent()

        val googleParsed = DefaultHttpsMavenRepositorySearchProvider.parseGoogleMavenGroupIndexXml(
            group = "androidx.compose.material3",
            xmlText = sampleGoogleXml,
            query = "material3"
        )
        assertEquals(2, googleParsed.size)
        assertEquals("1.4.0", googleParsed.first { it.artifact == "material3" }.latestVersion)
        assertEquals("Google Maven", googleParsed.first().repositoryOrigin)

        val sampleCentralJson = """
            {
              "response": {
                "numFound": 2,
                "docs": [
                  {
                    "g": "org.jetbrains.compose.components",
                    "a": "components-resources",
                    "latestVersion": "1.7.3",
                    "p": "jar"
                  },
                  {
                    "g": "io.ktor",
                    "a": "ktor-client-darwin",
                    "latestVersion": "3.0.3",
                    "p": "klib"
                  }
                ]
              }
            }
        """.trimIndent()

        val centralParsed = DefaultHttpsMavenRepositorySearchProvider.parseMavenCentralSolrJson(sampleCentralJson)
        assertEquals(2, centralParsed.size)
        val cmpRes = centralParsed.first { it.artifact == "components-resources" }
        assertTrue(cmpRes.isMultiplatformReady)
        assertEquals(KmpTargetSourceSet.COMMON_MAIN, cmpRes.recommendedTarget)

        val iosEngine = centralParsed.first { it.artifact == "ktor-client-darwin" }
        assertEquals(KmpTargetSourceSet.IOS_MAIN, iosEngine.recommendedTarget)

        // End-to-end ViewModel search call
        val fakeSearchProvider = object : MavenRepositorySearchProvider {
            override suspend fun searchRepositories(query: String): List<MavenSearchArtifact> {
                return googleParsed + centralParsed
            }
        }
        val repo = StudioWorkspaceRepository(
            context = context,
            mavenLibraryManager = MavenLibraryManager(
                context = context,
                ioDispatcher = Dispatchers.Main,
                searchProvider = fakeSearchProvider
            )
        )
        val vm = StudioViewModel(repo, FakeHotReloadGateway(), null, Dispatchers.Main)
        vm.searchMavenRepositories("compose")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertEquals(4, vm.uiState.value.mavenSearchResults.size)
    }

    @Test
    fun googleMavenParsing_exposesLatestStableAndNewerPreviewAndSkipsStubs() {
        val xml = """
            <androidx.compose.material3>
              <material3 versions="1.4.0,1.5.0-rc01,1.5.0,1.6.0-alpha01,1.6.0-alpha02"/>
              <material3-jvmstubs versions="1.5.0"/>
            </androidx.compose.material3>
        """.trimIndent()
        val res = DefaultHttpsMavenRepositorySearchProvider.parseGoogleMavenGroupIndexXml(
            "androidx.compose.material3", xml, "material3"
        )
        assertEquals(1, res.size)
        assertEquals("1.5.0", res[0].latestVersion)
        assertEquals("1.6.0-alpha02", res[0].latestPreviewVersion)
        val (stable, preview) = DefaultHttpsMavenRepositorySearchProvider.pickStableAndPreview(
            listOf("3.5.0-beta01", "3.6.3", "3.10.0", "3.7.0", "3.9.1")
        )
        assertEquals("3.10.0", stable)
        assertNull(preview)
    }

    @Test
    fun physicalDeviceUsbAndWifiDiscovery_andCodeChangeHotReload_pushesUpdatedCodeToDevice() {
        val gateway = FakeHotReloadGateway()
        val repo = StudioWorkspaceRepository(context)
        val vm = StudioViewModel(
            repository = repo,
            daemonGateway = gateway,
            networkObserver = null,
            ioDispatcher = Dispatchers.Main,
            hotReloadDebounceMs = 0L
        )
        vm.createNewProject("LiveReloadDemo", isCmp = false)

        // 1. Discover physical USB & Wireless devices
        vm.refreshConnectedDevices()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(2, vm.uiState.value.connectedDevices.size)
        assertTrue(vm.uiState.value.connectedDevices.any { it.transport == DeviceTransportType.USB })
        assertTrue(vm.uiState.value.connectedDevices.any { it.transport == DeviceTransportType.WIFI })

        // 2. Pair & connect wireless Android device
        vm.pairWirelessDevice("192.168.1.88:37123", "482910")
        vm.connectWirelessDevice("192.168.1.88:41555")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("192.168.1.88:37123", gateway.lastPairedHostPort)
        assertEquals("192.168.1.88:41555", gateway.lastConnectedHostPort)

        // 3. Select wireless physical device and enable Auto Hot Reload
        vm.selectTargetDevice("192.168.1.45:38541")
        vm.setAutoHotReloadEnabled(true)

        // 4. Edit Kotlin/Compose code -> automatically triggers Hot Reload to 192.168.1.45:38541!
        val updatedCompose = """
            package com.noteflow.ui
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            @Composable
            fun LiveBanner() { Text("Hot Reload Sans Fil Actif!") }
        """.trimIndent()
        vm.onEditorCodeChanged(updatedCompose, updatedCompose.length)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertEquals(1, gateway.hotReloadCalls)
        assertEquals("192.168.1.45:38541", gateway.lastHotReloadSerial)
        assertTrue(gateway.lastHotReloadFiles.values.any { it.contains("Hot Reload Sans Fil Actif!") })
        assertEquals(1, vm.uiState.value.hotReloadCount)
        assertTrue(vm.uiState.value.lastHotReloadResult?.success == true)
    }

    private class FakeHotReloadGateway : DaemonGateway {
        var lastPairedHostPort: String? = null
        var lastConnectedHostPort: String? = null
        var hotReloadCalls = 0
        var lastHotReloadSerial: String? = null
        var lastHotReloadFiles: Map<String, String> = emptyMap()

        override suspend fun checkHealth(config: DaemonPairingConfig) =
            DaemonStatus(true, "HTTPS TLS 1.2+")

        override suspend fun fetchRemoteIndex(config: DaemonPairingConfig): List<SymbolEntry> =
            emptyList()

        override suspend fun triggerBuild(
            config: DaemonPairingConfig,
            taskName: String,
            dirtyFiles: Map<String, String>
        ) = BuildRunRecord(
            projectName = "Demo",
            taskName = taskName,
            success = true,
            durationMs = 100L,
            timestampMs = 0L,
            logOutput = "OK"
        )

        override suspend fun listConnectedDevices(config: DaemonPairingConfig): List<ConnectedPhysicalDevice> =
            listOf(
                ConnectedPhysicalDevice("R5CW90ABCDE", "Pixel 9 Pro", "device", DeviceTransportType.USB),
                ConnectedPhysicalDevice("192.168.1.45:38541", "Galaxy Tab S10", "device", DeviceTransportType.WIFI)
            )

        override suspend fun pairWirelessDevice(
            config: DaemonPairingConfig,
            hostPort: String,
            pairingCode: String
        ): Pair<Boolean, String> {
            lastPairedHostPort = hostPort
            return true to "Successfully paired to $hostPort"
        }

        override suspend fun connectWirelessDevice(
            config: DaemonPairingConfig,
            hostPort: String
        ): Pair<Boolean, String> {
            lastConnectedHostPort = hostPort
            return true to "connected to $hostPort"
        }

        override suspend fun triggerHotReload(
            config: DaemonPairingConfig,
            deviceSerial: String,
            dirtyFiles: Map<String, String>
        ): HotReloadResult {
            hotReloadCalls++
            lastHotReloadSerial = deviceSerial
            lastHotReloadFiles = dirtyFiles
            val transport = if (deviceSerial.contains(':')) DeviceTransportType.WIFI else DeviceTransportType.USB
            return HotReloadResult(
                success = true,
                deviceSerial = deviceSerial,
                transport = transport,
                durationMs = 420L,
                reloadSequence = hotReloadCalls,
                message = "Hot Reload déployé sur $deviceSerial"
            )
        }
    }
}
