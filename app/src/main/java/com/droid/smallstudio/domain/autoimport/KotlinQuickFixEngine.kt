package com.droid.smallstudio.domain.autoimport

import com.droid.smallstudio.data.BuildDiagnostic

data class QuickFixResult(
    val fixedCode: String,
    val appliedFixesCount: Int,
    val summary: String
)

/**
 * Deterministic offline Quick Fix engine for common Kotlin / Jetpack Compose / KMP build errors:
 * - Removes broken/internal imports (e.g. `Cannot access '...': it is internal in file` or
 *   `Unresolved reference '...'` on an import statement).
 * - Runs unambiguous auto-imports for unresolved symbols in code.
 */
object KotlinQuickFixEngine {

    fun applyQuickFixes(
        code: String,
        diagnostics: List<BuildDiagnostic>,
        autoImportEngine: AutoImportEngine? = null
    ): QuickFixResult {
        if (code.isBlank() || diagnostics.isEmpty()) {
            return QuickFixResult(code, 0, "Aucune correction automatique applicable.")
        }

        val lines = code.lines().toMutableList()
        val linesToRemove = mutableSetOf<Int>()
        val actions = mutableListOf<String>()

        for (diag in diagnostics) {
            val lineIdx = (diag.line - 1).coerceIn(0, lines.lastIndex)
            val lineText = lines[lineIdx].trim()
            val msg = diag.message

            // 1. Broken import line: Unresolved reference on an import statement
            if (lineText.startsWith("import ") &&
                (msg.contains("Unresolved reference", ignoreCase = true) ||
                    msg.contains("Cannot access", ignoreCase = true) ||
                    msg.contains("is internal", ignoreCase = true))
            ) {
                if (linesToRemove.add(lineIdx)) {
                    actions.add("Import invalide supprimé (ligne ${diag.line})")
                }
                continue
            }

            // 2. Internal symbol error (e.g. `Cannot access 'val RowColumnParentData?.weight: Float': it is internal`)
            if (msg.contains("is internal", ignoreCase = true) || msg.contains("Cannot access", ignoreCase = true)) {
                val symbolMatch = Regex("""(?:val|fun|class|object|interface)\s+(?:[A-Za-z0-9_?.]+\.)?([A-Za-z_][A-Za-z0-9_]*)""")
                    .find(msg)
                val badSymbol = symbolMatch?.groupValues?.getOrNull(1)
                if (!badSymbol.isNullOrBlank()) {
                    lines.forEachIndexed { idx, l ->
                        val t = l.trim()
                        if (t.startsWith("import ") && t.substringAfterLast('.').removeSuffix(";") == badSymbol) {
                            if (linesToRemove.add(idx)) {
                                actions.add("Import interne « $badSymbol » supprimé (ligne ${idx + 1})")
                            }
                        }
                    }
                }
            }
        }

        var updatedCode = if (linesToRemove.isNotEmpty()) {
            lines.filterIndexed { idx, _ -> idx !in linesToRemove }.joinToString("\n")
        } else {
            code
        }

        // 3. Auto-import any unresolved identifiers in code using the project's AutoImportEngine
        if (autoImportEngine != null &&
            diagnostics.any { it.message.contains("Unresolved reference", ignoreCase = true) }
        ) {
            val autoRes = autoImportEngine.applyUnambiguousAutoImports(updatedCode)
            if (autoRes.addedImports.isNotEmpty()) {
                updatedCode = autoRes.updatedCode
                actions.add("${autoRes.addedImports.size} import(s) manquant(s) ajouté(s)")
            }
        }

        val count = actions.size
        val summary = if (count > 0) {
            actions.distinct().take(3).joinToString(" · ")
        } else {
            "Aucune correction rapide automatique trouvée — essayez « Corriger avec Gemini »."
        }
        return QuickFixResult(
            fixedCode = updatedCode,
            appliedFixesCount = count,
            summary = summary
        )
    }

    fun buildGeminiFixPrompt(
        filePath: String,
        code: String,
        diagnostics: List<BuildDiagnostic>
    ): String {
        val diagLines = diagnostics.joinToString("\n") { d ->
            "- ${d.file}:${d.line}:${d.column} [${d.severity.name}] ${d.message}"
        }
        return buildString {
            appendLine("Corrige les erreurs de compilation Kotlin / Jetpack Compose / Compose Multiplatform suivantes dans le fichier `$filePath`.")
            appendLine()
            appendLine("Erreurs du compilateur :")
            appendLine(diagLines)
            appendLine()
            appendLine("Code actuel de `$filePath` :")
            appendLine("```kotlin")
            appendLine(code.trimEnd())
            appendLine("```")
            appendLine()
            appendLine("Réponds uniquement avec le fichier Kotlin complet et corrigé dans un bloc ```kotlin ... ```.")
        }
    }

    fun extractKotlinCodeFromMarkdown(response: String): String? {
        val fenced = Regex("```(?:kotlin|kt)?\\s*\\n([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
            .find(response)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
        if (!fenced.isNullOrBlank()) return fenced + "\n"
        val trimmed = response.trim()
        return if (trimmed.startsWith("package ") || trimmed.startsWith("import ")) {
            trimmed + "\n"
        } else {
            null
        }
    }
}
