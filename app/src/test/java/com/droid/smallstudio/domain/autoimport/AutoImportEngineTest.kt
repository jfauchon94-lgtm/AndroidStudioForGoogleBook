package com.droid.smallstudio.domain.autoimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AutoImportEngineTest {

    private lateinit var engine: AutoImportEngine

    @Before
    fun setUp() {
        engine = AutoImportEngine()
    }

    @Test
    fun indexProjectFiles_extractsProjectClassesComposablesAndCmpConfig() {
        val kotlinFiles = mapOf(
            "composeApp/src/commonMain/kotlin/com/acme/dashboard/model/MetricSummary.kt" to """
                package com.acme.dashboard.model

                data class MetricSummary(val title: String, val deltaPercent: Double)
                enum class RefreshPolicy { LIVE, MANUAL }
            """.trimIndent(),
            "composeApp/src/commonMain/kotlin/com/acme/dashboard/ui/MetricCard.kt" to """
                package com.acme.dashboard.ui

                import androidx.compose.runtime.Composable

                @Composable
                fun MetricCard(label: String) {}

                object DashboardThemeTokens
            """.trimIndent()
        )
        val gradleFiles = mapOf(
            "composeApp/build.gradle.kts" to """
                plugins {
                    id("org.jetbrains.compose")
                }
                dependencies {
                    implementation("org.jetbrains.compose.components:components-resources:1.7.3")
                }
            """.trimIndent()
        )

        engine.indexProjectFiles(kotlinFiles, gradleFiles)

        assertTrue(engine.isComposeMultiplatformDetected())
        val symbols = engine.getIndexedSymbols()
        assertTrue(symbols.any { it.fqcn == "com.acme.dashboard.model.MetricSummary" && it.kind == SymbolKind.CLASS })
        assertTrue(symbols.any { it.fqcn == "com.acme.dashboard.model.RefreshPolicy" && it.kind == SymbolKind.ENUM })
        assertTrue(symbols.any { it.fqcn == "com.acme.dashboard.ui.MetricCard" && it.kind == SymbolKind.COMPOSABLE })
        assertTrue(symbols.any { it.fqcn == "com.acme.dashboard.ui.DashboardThemeTokens" && it.kind == SymbolKind.OBJECT })
        assertTrue(symbols.any { it.fqcn == "org.jetbrains.compose.resources.painterResource" && it.origin == SymbolOrigin.COMPOSE_MULTIPLATFORM })
    }

    @Test
    fun suggestCompletions_ranksProjectAndComposeSymbolsByPrefix() {
        engine.indexProjectFiles(
            kotlinFiles = mapOf(
                "app/src/main/java/com/acme/cards/LazyMetricGrid.kt" to """
                    package com.acme.cards
                    import androidx.compose.runtime.Composable
                    @Composable
                    fun LazyMetricGrid() {}
                """.trimIndent()
            )
        )

        val suggestions = engine.suggestCompletions(
            prefix = "Lazy",
            currentPackage = "com.acme.home"
        )

        assertTrue(suggestions.isNotEmpty())
        assertEquals("com.acme.cards.LazyMetricGrid", suggestions.first().fqcn)
        assertTrue(suggestions.any { it.fqcn == "androidx.compose.foundation.lazy.LazyColumn" })
        assertTrue(suggestions.any { it.fqcn == "androidx.compose.foundation.lazy.LazyRow" })
    }

    @Test
    fun insertImport_insertsAlphabeticallyUnderPackageWithoutDuplicatesOrSamePackage() {
        val source = """
            package com.acme.home

            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier

            @Composable
            fun HomePane(modifier: Modifier = Modifier) {
                Column {}
            }
        """.trimIndent()

        val withColumn = engine.insertImport(source, "androidx.compose.foundation.layout.Column")
        val lines = withColumn.lines()
        val importLines = lines.filter { it.startsWith("import ") }
        assertEquals(
            listOf(
                "import androidx.compose.foundation.layout.Column",
                "import androidx.compose.runtime.Composable",
                "import androidx.compose.ui.Modifier"
            ),
            importLines
        )

        // Duplicate insert must be idempotent
        val duplicateAttempt = engine.insertImport(withColumn, "androidx.compose.foundation.layout.Column")
        assertEquals(withColumn, duplicateAttempt)

        // Same-package insert must be ignored
        val samePackageAttempt = engine.insertImport(withColumn, "com.acme.home.HomeViewModel")
        assertEquals(withColumn, samePackageAttempt)
    }

    @Test
    fun applyUnambiguousAutoImports_addsUniqueSymbolsAndFlagsAmbiguousPreviewInCmp() {
        engine.indexProjectFiles(
            kotlinFiles = mapOf(
                "app/src/main/java/com/acme/domain/BuildStatusBadge.kt" to """
                    package com.acme.domain
                    import androidx.compose.runtime.Composable
                    @Composable
                    fun BuildStatusBadge() {}
                """.trimIndent()
            ),
            gradleFiles = mapOf(
                "build.gradle.kts" to "id(\"org.jetbrains.compose\")"
            )
        )

        val code = """
            package com.acme.screen

            @Preview
            @Composable
            fun ScreenContent() {
                LaunchedEffect(Unit) {}
                Column(modifier = Modifier.padding(16.dp)) {
                    BuildStatusBadge()
                }
            }
        """.trimIndent()

        val result = engine.applyUnambiguousAutoImports(code)

        assertTrue(result.addedImports.contains("androidx.compose.runtime.Composable"))
        assertTrue(result.addedImports.contains("androidx.compose.runtime.LaunchedEffect"))
        assertTrue(result.addedImports.contains("androidx.compose.foundation.layout.Column"))
        assertTrue(result.addedImports.contains("androidx.compose.ui.Modifier"))
        assertTrue(result.addedImports.contains("androidx.compose.foundation.layout.padding"))
        assertTrue(result.addedImports.contains("androidx.compose.ui.unit.dp"))
        assertTrue(result.addedImports.contains("com.acme.domain.BuildStatusBadge"))

        // @Preview is ambiguous when Compose Multiplatform is enabled (androidx vs org.jetbrains.compose)
        assertTrue(result.ambiguousSymbols.any { it.simpleName == "Preview" && it.candidates.size >= 2 })
        assertFalse(result.updatedCode.contains("import androidx.compose.ui.tooling.preview.Preview"))
    }

    @Test
    fun optimizeImports_removesUnusedImportsAndSortsRemaining() {
        val code = """
            package com.acme.screen

            import androidx.compose.ui.Modifier
            import androidx.compose.material3.Button
            import androidx.compose.runtime.Composable
            import java.util.UUID

            @Composable
            fun Header(modifier: Modifier = Modifier) {}
        """.trimIndent()

        val optimized = engine.optimizeImports(code)
        assertTrue(optimized.contains("import androidx.compose.runtime.Composable"))
        assertTrue(optimized.contains("import androidx.compose.ui.Modifier"))
        assertFalse(optimized.contains("import androidx.compose.material3.Button"))
        assertFalse(optimized.contains("import java.util.UUID"))
    }

    @Test
    fun syntaxHighlighterAndPreviewExtractor_detectTokensAndComposables() {
        val code = """
            package com.acme.ui
            // Header component
            @Preview
            @Composable
            fun StudioToolbar(count: Int = 42, title: String = "Build") {}
        """.trimIndent()

        val tokens = KotlinSyntaxHighlighter.tokenize(code)
        assertTrue(tokens.any { it.category == TokenCategory.KEYWORD })
        assertTrue(tokens.any { it.category == TokenCategory.ANNOTATION })
        assertTrue(tokens.any { it.category == TokenCategory.COMMENT })
        assertTrue(tokens.any { it.category == TokenCategory.NUMBER })
        assertTrue(tokens.any { it.category == TokenCategory.STRING })

        val previews = engine.extractComposablePreviews(code)
        assertEquals(listOf("StudioToolbar"), previews)
    }

    @Test
    fun applyUnambiguousAutoImports_addsGetValueAndSetValueForByRememberDelegates() {
        val code = """
            package com.droid.test

            @Composable
            fun CounterScreen() {
                var count by remember { mutableStateOf(0) }
                val label by rememberSaveable { mutableStateOf("Ok") }
                val helper by lazy { "stdlib" }
                Column(modifier = Modifier.safeDrawingPadding()) {
                    Text("${'$'}label: ${'$'}count")
                }
            }
        """.trimIndent()

        val result = engine.applyUnambiguousAutoImports(code)
        assertTrue(result.addedImports.contains("androidx.compose.runtime.remember"))
        assertTrue(result.addedImports.contains("androidx.compose.runtime.saveable.rememberSaveable"))
        assertTrue(result.addedImports.contains("androidx.compose.runtime.mutableStateOf"))
        assertTrue(result.addedImports.contains("androidx.compose.runtime.getValue"))
        assertTrue(result.addedImports.contains("androidx.compose.runtime.setValue"))
        assertTrue(result.addedImports.contains("androidx.compose.foundation.layout.safeDrawingPadding"))

        // Optimize imports must NEVER remove getValue or setValue when `by remember` is used!
        val optimized = engine.optimizeImports(result.updatedCode)
        assertTrue(optimized.contains("import androidx.compose.runtime.getValue"))
        assertTrue(optimized.contains("import androidx.compose.runtime.setValue"))
    }

    @Test
    fun applyUnambiguousAutoImports_addsOnlyGetValueForReadOnlyValByRemember() {
        val code = """
            package com.droid.test

            @Composable
            fun ReadOnlyScreen() {
                val title by remember { mutableStateOf("Bonjour") }
                Text(title)
            }
        """.trimIndent()

        val result = engine.applyUnambiguousAutoImports(code)
        assertTrue(result.addedImports.contains("androidx.compose.runtime.getValue"))
        assertFalse(result.addedImports.contains("androidx.compose.runtime.setValue"))
    }
}
