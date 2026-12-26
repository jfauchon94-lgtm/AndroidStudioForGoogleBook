package com.droid.smallstudio.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.droid.smallstudio.data.BuildRunRecord
import com.droid.smallstudio.data.DaemonGateway
import com.droid.smallstudio.data.DaemonPairingConfig
import com.droid.smallstudio.data.DaemonStatus
import com.droid.smallstudio.data.DefaultHttpsMavenRepositorySearchProvider
import com.droid.smallstudio.data.MavenLibraryManager
import com.droid.smallstudio.data.MavenRepositorySearchProvider
import com.droid.smallstudio.data.MavenSearchArtifact
import com.droid.smallstudio.data.StudioWorkspaceRepository
import com.droid.smallstudio.domain.autoimport.DependencyVersionUpdater
import com.droid.smallstudio.domain.autoimport.KmpTargetSourceSet
import com.droid.smallstudio.domain.autoimport.SymbolEntry
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class KmpDetectionAndUpdatesTest {

    @Test
    fun solrEcField_marksUnknownLibraryAsKmp_andModuleFileGivesRealTargets() {
        val json = """
            {"response":{"docs":[
              {"g":"com.example","a":"fancy-lib","latestVersion":"2.0.0",
               "ec":[".module","-kotlin-tooling-metadata.json",".pom"]},
              {"g":"com.example","a":"plain-lib","latestVersion":"1.0.0","ec":[".jar",".pom"]}
            ]}}
        """.trimIndent()
        val res = DefaultHttpsMavenRepositorySearchProvider.parseMavenCentralSolrJson(json)
        val fancy = res.first { it.artifact == "fancy-lib" }
        assertTrue(fancy.isMultiplatformReady)
        assertEquals(KmpTargetSourceSet.COMMON_MAIN, fancy.recommendedTarget)
        assertTrue(!res.first { it.artifact == "plain-lib" }.isMultiplatformReady)

        val module = """
            {"variants":[
              {"attributes":{"org.jetbrains.kotlin.platform.type":"androidJvm"}},
              {"attributes":{"org.jetbrains.kotlin.platform.type":"jvm"}},
              {"attributes":{"org.jetbrains.kotlin.platform.type":"native","org.jetbrains.kotlin.native.target":"ios_arm64"}}
            ]}
        """.trimIndent()
        val platforms = DefaultHttpsMavenRepositorySearchProvider.parseModulePlatforms(module)
        assertEquals(setOf("android", "desktop", "ios"), platforms)
        assertEquals(KmpTargetSourceSet.COMMON_MAIN, DefaultHttpsMavenRepositorySearchProvider.targetFromPlatforms(platforms))
        assertEquals(
            KmpTargetSourceSet.IOS_MAIN,
            DefaultHttpsMavenRepositorySearchProvider.targetFromPlatforms(setOf("ios"))
        )
        assertEquals(
            KmpTargetSourceSet.DESKTOP_MAIN,
            DefaultHttpsMavenRepositorySearchProvider.targetFromPlatforms(setOf("desktop"))
        )
    }

    @Test
    fun versionUpdater_editsVersionRefInlineAndDirectNotation() {
        val toml = """
            [versions]
            window = "1.5.0"
            coil = "3.0.0"

            [libraries]
            androidx-window = { module = "androidx.window:window", version.ref = "window" }
            coil-compose = { group = "io.coil-kt.coil3", name = "coil-compose", version = "3.0.0" }
        """.trimIndent()
        val gradle = "dependencies { implementation(\"io.ktor:ktor-client-core:3.0.0\") }"
        val files = mapOf("gradle/libs.versions.toml" to toml, "app/build.gradle.kts" to gradle)

        val a = DependencyVersionUpdater.applyUpdate(files, "androidx.window", "window", "1.6.0")
        assertTrue(a.getValue("gradle/libs.versions.toml").contains("window = \"1.6.0\""))

        val b = DependencyVersionUpdater.applyUpdate(files, "io.coil-kt.coil3", "coil-compose", "3.7.0")
        assertTrue(b.getValue("gradle/libs.versions.toml").contains("name = \"coil-compose\", version = \"3.7.0\""))

        val c = DependencyVersionUpdater.applyUpdate(files, "io.ktor", "ktor-client-core", "3.4.0")
        assertTrue(c.getValue("app/build.gradle.kts").contains("io.ktor:ktor-client-core:3.4.0"))
    }

    @Test
    fun viewModel_checksUpdatesAndAppliesStableVersionToVersionCatalog() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = object : MavenRepositorySearchProvider {
            override suspend fun searchRepositories(query: String): List<MavenSearchArtifact> = emptyList()
            override suspend fun latestVersions(group: String, artifact: String): Pair<String?, String?>? =
                "99.0.0" to "100.0.0-alpha01"
        }
        val repo = StudioWorkspaceRepository(
            context,
            mavenLibraryManager = MavenLibraryManager(context, ioDispatcher = Dispatchers.Main, searchProvider = provider)
        )
        repo.ensureSeedWorkspaces()
        repo.saveUiPreference("active_project_id", "NoteFlowCompose")
        val gateway = object : DaemonGateway {
            override suspend fun checkHealth(config: DaemonPairingConfig) = DaemonStatus(false, "Local")
            override suspend fun fetchRemoteIndex(config: DaemonPairingConfig): List<SymbolEntry> = emptyList()
            override suspend fun triggerBuild(config: DaemonPairingConfig, taskName: String, dirtyFiles: Map<String, String>) =
                BuildRunRecord(projectName = "p", taskName = taskName, success = true, durationMs = 1L, timestampMs = 0L, logOutput = "OK")
        }
        val vm = StudioViewModel(repo, gateway, null, Dispatchers.Main)
        vm.checkDependencyUpdates()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val update = vm.uiState.value.availableUpdates.firstOrNull { it.coordinateKey == "androidx.window:window" }
        assertTrue("Mise à jour attendue pour androidx.window", update != null)
        assertEquals("99.0.0", update!!.latestStable)
        assertEquals("100.0.0-alpha01", update.latestPreview)

        vm.applyDependencyUpdate(update, "99.0.0")
        val toml = repo.readFile("NoteFlowCompose", "gradle/libs.versions.toml")
        assertTrue(toml.contains("\"99.0.0\""))
        assertTrue(vm.uiState.value.availableUpdates.none { it.coordinateKey == "androidx.window:window" })
    }
}
