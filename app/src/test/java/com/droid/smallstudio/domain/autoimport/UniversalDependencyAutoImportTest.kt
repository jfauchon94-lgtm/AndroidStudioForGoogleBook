package com.droid.smallstudio.domain.autoimport

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalDependencyAutoImportTest {

    @Test
    fun gradleDependencyParser_parsesLibsVersionsTomlAndBuildGradleKtsCoordinates() {
        val files = mapOf(
            "gradle/libs.versions.toml" to """
                [versions]
                composeBom = "2026.03.01"
                coil = "3.1.0"
                retrofit = "2.11.0"
                window = "1.5.0"

                [libraries]
                androidx-compose-bom = { group = "androidx.compose", name = "compose-bom", version.ref = "composeBom" }
                androidx-compose-material3 = { group = "androidx.compose.material3", name = "material3" }
                coil-compose = { module = "io.coil-kt.coil3:coil-compose", version.ref = "coil" }
                retrofit-core = { group = "com.squareup.retrofit2", name = "retrofit", version.ref = "retrofit" }
                androidx-window = "androidx.window:window:1.5.0"

                [bundles]
                network = ["retrofit-core"]
            """.trimIndent(),
            "app/build.gradle.kts" to """
                val ktorVersion = "3.0.2"
                dependencies {
                    implementation(platform(libs.androidx.compose.bom))
                    implementation(libs.androidx.compose.material3)
                    implementation(libs.bundles.network)
                    implementation("io.ktor:ktor-client-core:${'$'}ktorVersion")
                    testImplementation("app.cash.turbine:turbine:1.2.0")
                }
            """.trimIndent()
        )

        val deps = GradleDependencyParser.parseProjectDependencies(files)
        val keys = deps.map { it.coordinateKey }.toSet()

        assertTrue(keys.contains("androidx.compose:compose-bom"))
        assertTrue(keys.contains("androidx.compose.material3:material3"))
        // Declared in libs.versions.toml even before explicit build.gradle.kts reference:
        assertTrue(keys.contains("io.coil-kt.coil3:coil-compose"))
        assertTrue(keys.contains("androidx.window:window"))
        // Bundle & interpolated & direct coordinates from build.gradle.kts:
        assertTrue(keys.contains("com.squareup.retrofit2:retrofit"))
        assertTrue(keys.contains("io.ktor:ktor-client-core"))
        assertTrue(keys.contains("app.cash.turbine:turbine"))

        val ktor = deps.first { it.coordinateKey == "io.ktor:ktor-client-core" }
        assertEquals("3.0.2", ktor.version)
    }

    @Test
    fun jarAarBytecodeIndexer_extractsClassesComposablesValueMangledFunctionsAndProperties() {
        // Synthesize a minimal valid JVM .class file for com/acme/lib/PagerWidgetsKt
        // with:
        //  1) public static HorizontalPager--8jOkeI(Landroidx/compose/runtime/Composer;I)V -> COMPOSABLE "HorizontalPager"
        //  2) public static animateBounce(Landroidx/compose/ui/Modifier;)Landroidx/compose/ui/Modifier; -> FUNCTION "animateBounce"
        //  3) public static getSpacingToken()I + "spacingToken" in constant pool -> PROPERTY "spacingToken"
        // Plus a public class com/acme/lib/HttpClientEngine -> CLASS "HttpClientEngine"
        val facadeClassBytes = buildSyntheticClassFile(
            internalClassName = "com/acme/lib/PagerWidgetsKt",
            accessFlags = 0x0001 or 0x0010, // public final
            includePublicCtor = false,
            staticMethods = listOf(
                "HorizontalPager--8jOkeI" to "(Landroidx/compose/runtime/Composer;I)V",
                "animateBounce" to "(Landroidx/compose/ui/Modifier;)Landroidx/compose/ui/Modifier;",
                "getSpacingToken" to "()I",
                "getLocalAcmeTheme" to "()Ljava/lang/Object;"
            ),
            extraUtf8PoolStrings = listOf("spacingToken", "LocalAcmeTheme")
        )
        val regularClassBytes = buildSyntheticClassFile(
            internalClassName = "com/acme/lib/HttpClientEngine",
            accessFlags = 0x0001 or 0x0200 or 0x0400, // public abstract interface
            includePublicCtor = false,
            staticMethods = emptyList(),
            extraUtf8PoolStrings = emptyList()
        )

        val jarOut = ByteArrayOutputStream()
        ZipOutputStream(jarOut).use { zos ->
            zos.putNextEntry(ZipEntry("com/acme/lib/PagerWidgetsKt.class"))
            zos.write(facadeClassBytes)
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("com/acme/lib/HttpClientEngine.class"))
            zos.write(regularClassBytes)
            zos.closeEntry()
        }

        val extracted = JarAarBytecodeIndexer.indexJarBytes(jarOut.toByteArray(), "com.acme:widgets")
        val byName = extracted.associateBy { it.simpleName }

        assertEquals(SymbolKind.COMPOSABLE, byName["HorizontalPager"]?.kind)
        assertEquals("com.acme.lib.HorizontalPager", byName["HorizontalPager"]?.fqcn)

        assertEquals(SymbolKind.FUNCTION, byName["animateBounce"]?.kind)
        assertEquals("com.acme.lib.animateBounce", byName["animateBounce"]?.fqcn)

        assertEquals(SymbolKind.PROPERTY, byName["spacingToken"]?.kind)
        assertEquals("com.acme.lib.spacingToken", byName["spacingToken"]?.fqcn)

        assertEquals(SymbolKind.PROPERTY, byName["LocalAcmeTheme"]?.kind)
        assertEquals("com.acme.lib.LocalAcmeTheme", byName["LocalAcmeTheme"]?.fqcn)

        assertEquals(SymbolKind.INTERFACE, byName["HttpClientEngine"]?.kind)
        assertFalse(byName.containsKey("PagerWidgetsKt"))
    }

    @Test
    fun autoImportEngine_scopesCatalogToDeclaredLibrariesAndResolvesSymbolUnderCursor() {
        val fakeCatalog = object : LibrarySymbolCatalog {
            override fun resolveSymbolsForLibraries(libraries: Set<DeclaredLibrary>): List<SymbolEntry> {
                val coords = libraries.map { it.coordinateKey }.toSet()
                val out = mutableListOf<SymbolEntry>()
                if (coords.contains("io.coil-kt.coil3:coil-compose")) {
                    out.add(
                        SymbolEntry(
                            simpleName = "AsyncImage",
                            packageName = "coil3.compose",
                            kind = SymbolKind.COMPOSABLE,
                            origin = SymbolOrigin.EXTERNAL_LIBRARY
                        )
                    )
                }
                if (coords.contains("org.jetbrains.kotlinx:kotlinx-coroutines-core")) {
                    out.add(
                        SymbolEntry(
                            simpleName = "Flow",
                            packageName = "kotlinx.coroutines.flow",
                            kind = SymbolKind.INTERFACE,
                            origin = SymbolOrigin.EXTERNAL_LIBRARY
                        )
                    )
                }
                if (coords.contains("androidx.constraintlayout:constraintlayout")) {
                    out.add(
                        SymbolEntry(
                            simpleName = "Flow",
                            packageName = "androidx.constraintlayout.helper.widget",
                            kind = SymbolKind.CLASS,
                            origin = SymbolOrigin.EXTERNAL_LIBRARY
                        )
                    )
                }
                if (coords.contains("androidx.compose.animation:animation")) {
                    out.add(
                        SymbolEntry(
                            simpleName = "animateContentSize",
                            packageName = "androidx.compose.animation",
                            kind = SymbolKind.FUNCTION,
                            origin = SymbolOrigin.JETPACK_COMPOSE
                        )
                    )
                }
                return out
            }
        }

        val engine = AutoImportEngine()
        engine.indexProjectFiles(
            kotlinFiles = emptyMap(),
            gradleFiles = mapOf(
                "gradle/libs.versions.toml" to """
                    [libraries]
                    coil-compose = "io.coil-kt.coil3:coil-compose:3.1.0"
                    coroutines-core = "org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0"
                    compose-animation = "androidx.compose.animation:animation:1.10.6"
                """.trimIndent()
            ),
            catalogProvider = fakeCatalog
        )

        assertEquals(3, engine.getDeclaredLibraries().size)

        val code = """
            package com.demo.feature

            fun loadStream(): Flow<String> {
                AsyncImage()
                Modifier.animateContentSize()
            }
        """.trimIndent()

        // 1. Flow is UNAMBIGUOUS because constraintlayout is NOT in libs.versions.toml!
        val autoResult = engine.applyUnambiguousAutoImports(code)
        assertTrue(autoResult.addedImports.contains("kotlinx.coroutines.flow.Flow"))
        assertTrue(autoResult.addedImports.contains("coil3.compose.AsyncImage"))
        assertTrue(autoResult.addedImports.contains("androidx.compose.animation.animateContentSize"))

        // 2. Cursor-targeted Alt+Enter on "animateContentSize" method after dot '.'
        val methodOffset = code.indexOf("animateContentSize") + 4
        val cursorRes = engine.inspectSymbolAtCursor(code, methodOffset)
        assertTrue(cursorRes is CursorImportAction.ImportedSingle)
        val imported = cursorRes as CursorImportAction.ImportedSingle
        assertEquals("androidx.compose.animation.animateContentSize", imported.symbol.fqcn)
        assertTrue(imported.updatedCode.contains("import androidx.compose.animation.animateContentSize"))
    }

    private fun buildSyntheticClassFile(
        internalClassName: String,
        accessFlags: Int,
        includePublicCtor: Boolean,
        staticMethods: List<Pair<String, String>>,
        extraUtf8PoolStrings: List<String>
    ): ByteArray {
        val utf8Items = mutableListOf<String>()
        fun addUtf8(s: String): Int {
            val existing = utf8Items.indexOf(s)
            if (existing >= 0) return existing + 1
            utf8Items.add(s)
            return utf8Items.size
        }

        val thisNameUtf = addUtf8(internalClassName)
        val superNameUtf = addUtf8("java/lang/Object")
        val initUtf = addUtf8("<init>")
        val voidDescUtf = addUtf8("()V")
        val methodRefs = staticMethods.map { (n, d) -> addUtf8(n) to addUtf8(d) }
        extraUtf8PoolStrings.forEach { addUtf8(it) }

        val thisClassIdx = utf8Items.size + 1
        val superClassIdx = utf8Items.size + 2
        val cpCount = utf8Items.size + 3

        val baos = ByteArrayOutputStream()
        val out = DataOutputStream(baos)
        out.writeInt(0xCAFEBABE.toInt())
        out.writeShort(0)
        out.writeShort(61) // Java 17
        out.writeShort(cpCount)

        for (s in utf8Items) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            out.writeByte(1) // CONSTANT_Utf8
            out.writeShort(bytes.size)
            out.write(bytes)
        }
        out.writeByte(7) // CONSTANT_Class this
        out.writeShort(thisNameUtf)
        out.writeByte(7) // CONSTANT_Class super
        out.writeShort(superNameUtf)

        out.writeShort(accessFlags)
        out.writeShort(thisClassIdx)
        out.writeShort(superClassIdx)
        out.writeShort(0) // interfaces_count
        out.writeShort(0) // fields_count

        val totalMethods = methodRefs.size + (if (includePublicCtor) 1 else 0)
        out.writeShort(totalMethods)
        if (includePublicCtor) {
            out.writeShort(0x0001) // ACC_PUBLIC
            out.writeShort(initUtf)
            out.writeShort(voidDescUtf)
            out.writeShort(0)
        }
        for ((nameIdx, descIdx) in methodRefs) {
            out.writeShort(0x0009) // ACC_PUBLIC | ACC_STATIC
            out.writeShort(nameIdx)
            out.writeShort(descIdx)
            out.writeShort(0) // attributes_count
        }
        out.writeShort(0) // class attributes_count
        out.flush()
        return baos.toByteArray()
    }
}
