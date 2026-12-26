package com.droid.smallstudio.domain.autoimport

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.droid.smallstudio.data.MavenArtifactFetcher
import com.droid.smallstudio.data.MavenLibraryManager
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class GradleUpdaterAndLibraryDownloadTest {

    @Test
    fun addLibraryDependency_cmpProject_insertsIntoMatchingTargetSourceSetBlock() {
        val initialCmpGradle = """
            plugins {
                id("org.jetbrains.kotlin.multiplatform")
                id("org.jetbrains.compose")
                id("org.jetbrains.kotlin.plugin.compose")
            }

            kotlin {
                androidTarget()
                jvm("desktop")
                iosArm64()
                sourceSets {
                    commonMain.dependencies {
                        implementation("org.jetbrains.compose.material3:material3:1.7.3")
                    }
                    androidMain.dependencies {
                        implementation("androidx.activity:activity-compose:1.13.0")
                    }
                }
            }
        """.trimIndent()

        // 1. Insert Coil Compose into existing commonMain.dependencies block
        val afterCommon = GradleBuildFileUpdater.addLibraryDependency(
            buildGradleContent = initialCmpGradle,
            group = "io.coil-kt.coil3",
            artifact = "coil-compose",
            version = "3.1.0",
            isComposeMultiplatform = true,
            targetSourceSet = KmpTargetSourceSet.COMMON_MAIN
        )
        assertFalse(afterCommon.alreadyPresent)
        assertTrue(afterCommon.updatedBuildGradle.contains("""implementation("io.coil-kt.coil3:coil-compose:3.1.0")"""))
        // Verify coil-compose was inserted inside commonMain.dependencies (before androidMain.dependencies)
        val coilIdx = afterCommon.updatedBuildGradle.indexOf("io.coil-kt.coil3:coil-compose:3.1.0")
        val androidIdx = afterCommon.updatedBuildGradle.indexOf("androidMain.dependencies")
        assertTrue("Expected coil-compose inside commonMain before androidMain", coilIdx in 1 until androidIdx)

        // 2. Insert Ktor OkHttp into existing androidMain.dependencies block
        val afterAndroid = GradleBuildFileUpdater.addLibraryDependency(
            buildGradleContent = afterCommon.updatedBuildGradle,
            group = "io.ktor",
            artifact = "ktor-client-okhttp",
            version = "3.0.3",
            isComposeMultiplatform = true,
            targetSourceSet = KmpTargetSourceSet.ANDROID_MAIN
        )
        val okhttpIdx = afterAndroid.updatedBuildGradle.indexOf("io.ktor:ktor-client-okhttp:3.0.3")
        val androidBlockIdx = afterAndroid.updatedBuildGradle.indexOf("androidMain.dependencies")
        assertTrue("Expected ktor-client-okhttp inside androidMain.dependencies", okhttpIdx > androidBlockIdx)

        // 3. Insert Coroutines Swing into missing desktopMain target -> creates desktopMain block inside sourceSets!
        val afterDesktop = GradleBuildFileUpdater.addLibraryDependency(
            buildGradleContent = afterAndroid.updatedBuildGradle,
            group = "org.jetbrains.kotlinx",
            artifact = "kotlinx-coroutines-swing",
            version = "1.9.0",
            isComposeMultiplatform = true,
            targetSourceSet = KmpTargetSourceSet.DESKTOP_MAIN
        )
        assertTrue(afterDesktop.updatedBuildGradle.contains("desktopMain"))
        assertTrue(
            afterDesktop.updatedBuildGradle.contains("""implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")""")
        )

        // 4. Duplicate insertion must be idempotent
        val duplicate = GradleBuildFileUpdater.addLibraryDependency(
            buildGradleContent = afterDesktop.updatedBuildGradle,
            group = "io.coil-kt.coil3",
            artifact = "coil-compose",
            version = "3.1.0",
            isComposeMultiplatform = true,
            targetSourceSet = KmpTargetSourceSet.COMMON_MAIN
        )
        assertTrue(duplicate.alreadyPresent)
        assertEquals(afterDesktop.updatedBuildGradle, duplicate.updatedBuildGradle)
    }

    @Test
    fun addLibraryDependency_androidProjectWithVersionCatalog_updatesTomlAndBuildGradleKts() {
        val toml = """
            [versions]
            composeBom = "2026.03.01"

            [libraries]
            androidx-compose-bom = { group = "androidx.compose", name = "compose-bom", version.ref = "composeBom" }
        """.trimIndent()

        val androidGradle = """
            plugins {
                id("com.android.application")
            }

            dependencies {
                implementation(platform(libs.androidx.compose.bom))
            }
        """.trimIndent()

        val res = GradleBuildFileUpdater.addLibraryDependency(
            buildGradleContent = androidGradle,
            group = "androidx.navigation3",
            artifact = "navigation3-ui",
            version = "1.0.1",
            isComposeMultiplatform = false,
            targetSourceSet = KmpTargetSourceSet.ANDROID_APP,
            existingTomlContent = toml
        )

        val updatedToml = res.updatedToml
        assertNotNull(updatedToml)
        assertTrue(updatedToml!!.contains("navigation3-ui"))
        assertTrue(updatedToml.contains("1.0.1"))
        assertTrue(res.updatedBuildGradle.contains("implementation(libs."))

        // Verify GradleDependencyParser parses both singular libs.version.toml and libs.versions.toml!
        val parsed = GradleDependencyParser.parseProjectDependencies(
            mapOf(
                "gradle/libs.version.toml" to updatedToml,
                "app/build.gradle.kts" to res.updatedBuildGradle
            )
        )
        assertTrue(parsed.any { it.coordinateKey == "androidx.navigation3:navigation3-ui" })
    }

    @Test
    fun mavenLibraryManager_downloadsJarExtractsBytecodeAndScopesToDeclaredLibraries() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val fakeFetcher = object : MavenArtifactFetcher {
            override suspend fun fetchArtifactArchive(
                group: String,
                artifact: String,
                version: String,
                destDir: File
            ): File {
                destDir.mkdirs()
                val jarFile = File(destDir, "$artifact-$version.jar")
                val classBytes = synthesizeComposableClass(
                    internalClassName = "coil3/compose/AsyncImageKt",
                    composableMethodName = "AsyncImage"
                )
                ZipOutputStream(jarFile.outputStream()).use { zos ->
                    zos.putNextEntry(ZipEntry("coil3/compose/AsyncImageKt.class"))
                    zos.write(classBytes)
                    zos.closeEntry()
                }
                return jarFile
            }
        }

        val manager = MavenLibraryManager(ctx, fakeFetcher)
        assertTrue(manager.presetCatalog().isNotEmpty())

        val result = manager.downloadAndIndexLibrary("io.coil-kt.coil3", "coil-compose", "3.1.0")
        assertTrue(result.archiveFile.exists())
        assertTrue(result.extractedSymbols.any { it.fqcn == "coil3.compose.AsyncImage" && it.kind == SymbolKind.COMPOSABLE })

        // Verify persisted symbols reload ONLY when io.coil-kt.coil3:coil-compose is in declared libraries!
        val loadedWhenDeclared = manager.loadAllDownloadedSymbolsForLibraries(setOf("io.coil-kt.coil3:coil-compose"))
        assertTrue(loadedWhenDeclared.any { it.fqcn == "coil3.compose.AsyncImage" })

        val loadedWhenUndeclared = manager.loadAllDownloadedSymbolsForLibraries(setOf("androidx.window:window"))
        assertFalse(loadedWhenUndeclared.any { it.fqcn == "coil3.compose.AsyncImage" })
    }

    private fun synthesizeComposableClass(
        internalClassName: String,
        composableMethodName: String
    ): ByteArray {
        val pool = listOf(
            internalClassName,
            "java/lang/Object",
            composableMethodName,
            "(Landroidx/compose/runtime/Composer;I)V"
        )
        val baos = ByteArrayOutputStream()
        val out = DataOutputStream(baos)
        out.writeInt(0xCAFEBABE.toInt())
        out.writeShort(0)
        out.writeShort(61)
        out.writeShort(pool.size + 3)
        for (s in pool) {
            val b = s.toByteArray(Charsets.UTF_8)
            out.writeByte(1)
            out.writeShort(b.size)
            out.write(b)
        }
        out.writeByte(7); out.writeShort(1)
        out.writeByte(7); out.writeShort(2)
        out.writeShort(0x0011) // ACC_PUBLIC | ACC_FINAL
        out.writeShort(5)
        out.writeShort(6)
        out.writeShort(0)
        out.writeShort(0)
        out.writeShort(1)
        out.writeShort(0x0009) // ACC_PUBLIC | ACC_STATIC
        out.writeShort(3)
        out.writeShort(4)
        out.writeShort(0)
        out.writeShort(0)
        out.flush()
        return baos.toByteArray()
    }
}
