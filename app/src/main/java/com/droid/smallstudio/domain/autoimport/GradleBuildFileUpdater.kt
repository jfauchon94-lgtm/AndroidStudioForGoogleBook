package com.droid.smallstudio.domain.autoimport

enum class KmpTargetSourceSet(
    val sourceSetName: String,
    val displayLabel: String
) {
    ANDROID_APP("dependencies", "Android · dependencies"),
    COMMON_MAIN("commonMain", "CMP · commonMain (Partagé)"),
    ANDROID_MAIN("androidMain", "CMP · androidMain"),
    DESKTOP_MAIN("desktopMain", "CMP · desktopMain / JVM"),
    IOS_MAIN("iosMain", "CMP · iosMain"),
    WASM_JS_MAIN("wasmJsMain", "CMP · wasmJsMain / Web"),
    COMMON_TEST("commonTest", "CMP · commonTest")
}

data class GradleWriteResult(
    val updatedBuildGradle: String,
    val updatedToml: String? = null,
    val insertedExpression: String = "",
    val alreadyPresent: Boolean = false
)

/**
 * AST/Brace-aware updater for build.gradle.kts and gradle/libs.versions.toml (or libs.version.toml).
 * Supports both Android top-level `dependencies { ... }` and Compose Multiplatform
 * `kotlin { sourceSets { <target>.dependencies { ... } } }` blocks.
 */
object GradleBuildFileUpdater {

    fun detectKmpTargetsInBuildScript(buildGradleContent: String): List<KmpTargetSourceSet> {
        val targets = mutableListOf(KmpTargetSourceSet.COMMON_MAIN)
        if (buildGradleContent.contains("androidTarget") || buildGradleContent.contains("androidMain")) {
            targets.add(KmpTargetSourceSet.ANDROID_MAIN)
        }
        if (buildGradleContent.contains("jvm(") ||
            buildGradleContent.contains("desktopMain") ||
            buildGradleContent.contains("jvmMain")
        ) {
            targets.add(KmpTargetSourceSet.DESKTOP_MAIN)
        }
        if (buildGradleContent.contains("ios") || buildGradleContent.contains("iosMain")) {
            targets.add(KmpTargetSourceSet.IOS_MAIN)
        }
        if (buildGradleContent.contains("wasmJs") ||
            buildGradleContent.contains("js(") ||
            buildGradleContent.contains("wasmJsMain") ||
            buildGradleContent.contains("jsMain")
        ) {
            targets.add(KmpTargetSourceSet.WASM_JS_MAIN)
        }
        targets.add(KmpTargetSourceSet.COMMON_TEST)
        return targets.distinct()
    }

    fun addLibraryDependency(
        buildGradleContent: String,
        group: String,
        artifact: String,
        version: String,
        isComposeMultiplatform: Boolean,
        targetSourceSet: KmpTargetSourceSet,
        configuration: String = "implementation",
        existingTomlContent: String? = null
    ): GradleWriteResult {
        val cleanGroup = group.trim()
        val cleanArtifact = artifact.trim()
        val cleanVersion = version.trim()
        val coordinatePrefix = "$cleanGroup:$cleanArtifact"

        var updatedToml: String? = existingTomlContent
        val depExpression: String

        if (existingTomlContent != null) {
            val (newToml, alias) = upsertTomlCatalogEntry(
                tomlContent = existingTomlContent,
                group = cleanGroup,
                artifact = cleanArtifact,
                version = cleanVersion
            )
            updatedToml = newToml
            val kotlinAccessor = alias.replace('-', '.').replace('_', '.')
            depExpression = "$configuration(libs.$kotlinAccessor)"
        } else {
            val fullCoord = if (cleanVersion.isNotEmpty()) {
                "$coordinatePrefix:$cleanVersion"
            } else {
                coordinatePrefix
            }
            depExpression = "$configuration(\"$fullCoord\")"
        }

        return if (isComposeMultiplatform && targetSourceSet != KmpTargetSourceSet.ANDROID_APP) {
            insertIntoKmpTargetSourceSet(
                script = buildGradleContent,
                target = targetSourceSet,
                coordinatePrefix = coordinatePrefix,
                depExpression = depExpression,
                updatedToml = updatedToml
            )
        } else {
            insertIntoTopLevelDependencies(
                script = buildGradleContent,
                coordinatePrefix = coordinatePrefix,
                depExpression = depExpression,
                updatedToml = updatedToml
            )
        }
    }

    private fun insertIntoTopLevelDependencies(
        script: String,
        coordinatePrefix: String,
        depExpression: String,
        updatedToml: String?
    ): GradleWriteResult {
        if (script.contains(coordinatePrefix) || script.contains(depExpression)) {
            return GradleWriteResult(script, updatedToml, depExpression, alreadyPresent = true)
        }

        val depBlockRegex = Regex("""(?:^|\n)([ \t]*)dependencies\s*\{""")
        val match = depBlockRegex.find(script)
        if (match != null) {
            val openBrace = script.indexOf('{', match.range.first)
            val closeBrace = findMatchingClosingBrace(script, openBrace)
            if (closeBrace > openBrace) {
                val baseIndent = match.groupValues[1]
                val innerIndent = "$baseIndent    "
                val updated = insertLineBeforeClosingBrace(script, closeBrace, "$innerIndent$depExpression", baseIndent)
                return GradleWriteResult(updated, updatedToml, depExpression, alreadyPresent = false)
            }
        }

        val appended = script.trimEnd() + "\n\ndependencies {\n    $depExpression\n}\n"
        return GradleWriteResult(appended, updatedToml, depExpression, alreadyPresent = false)
    }

    private fun insertIntoKmpTargetSourceSet(
        script: String,
        target: KmpTargetSourceSet,
        coordinatePrefix: String,
        depExpression: String,
        updatedToml: String?
    ): GradleWriteResult {
        val effectiveTargetName = resolveEffectiveSourceSetName(script, target)

        // 1. Check `<target>.dependencies { ... }`
        val directTargetDepsRe = Regex("""([ \t]*)${Regex.escape(effectiveTargetName)}\s*\.\s*dependencies\s*\{""")
        val directMatch = directTargetDepsRe.find(script)
        if (directMatch != null) {
            val openBrace = script.indexOf('{', directMatch.range.first)
            val closeBrace = findMatchingClosingBrace(script, openBrace)
            if (closeBrace > openBrace) {
                val blockBody = script.substring(openBrace, closeBrace + 1)
                if (blockBody.contains(coordinatePrefix) || blockBody.contains(depExpression)) {
                    return GradleWriteResult(script, updatedToml, depExpression, alreadyPresent = true)
                }
                val baseIndent = directMatch.groupValues[1]
                val updated = insertLineBeforeClosingBrace(
                    script,
                    closeBrace,
                    "$baseIndent    $depExpression",
                    baseIndent
                )
                return GradleWriteResult(updated, updatedToml, depExpression, alreadyPresent = false)
            }
        }

        // 2. Check `val <target> by getting { ... }` or `<target> { ... }`
        val blockTargetRe = Regex(
            """([ \t]*)(?:val\s+${Regex.escape(effectiveTargetName)}\s+by\s+(?:getting|creating)\s*\{|${Regex.escape(effectiveTargetName)}\s*\{)"""
        )
        val blockMatch = blockTargetRe.find(script)
        if (blockMatch != null) {
            val outerOpen = script.indexOf('{', blockMatch.range.first)
            val outerClose = findMatchingClosingBrace(script, outerOpen)
            if (outerClose > outerOpen) {
                val outerSlice = script.substring(outerOpen, outerClose + 1)
                if (outerSlice.contains(coordinatePrefix) || outerSlice.contains(depExpression)) {
                    return GradleWriteResult(script, updatedToml, depExpression, alreadyPresent = true)
                }
                val innerDepsMatch = Regex("""([ \t]*)dependencies\s*\{""").find(outerSlice)
                if (innerDepsMatch != null) {
                    val innerOpenInScript = outerOpen + outerSlice.indexOf('{', innerDepsMatch.range.first)
                    val innerCloseInScript = findMatchingClosingBrace(script, innerOpenInScript)
                    if (innerCloseInScript > innerOpenInScript) {
                        val depIndent = innerDepsMatch.groupValues[1]
                        val updated = insertLineBeforeClosingBrace(
                            script,
                            innerCloseInScript,
                            "$depIndent    $depExpression",
                            depIndent
                        )
                        return GradleWriteResult(updated, updatedToml, depExpression, alreadyPresent = false)
                    }
                } else {
                    val baseIndent = blockMatch.groupValues[1]
                    val depSubBlock = "$baseIndent    dependencies {\n$baseIndent        $depExpression\n$baseIndent    }"
                    val updated = insertLineBeforeClosingBrace(script, outerClose, depSubBlock, baseIndent)
                    return GradleWriteResult(updated, updatedToml, depExpression, alreadyPresent = false)
                }
            }
        }

        // 3. Target block does not exist yet -> insert inside `sourceSets { ... }`
        val sourceSetsRe = Regex("""([ \t]*)sourceSets\s*\{""")
        val ssMatch = sourceSetsRe.find(script)
        if (ssMatch != null) {
            val ssOpen = script.indexOf('{', ssMatch.range.first)
            val ssClose = findMatchingClosingBrace(script, ssOpen)
            if (ssClose > ssOpen) {
                val ssIndent = ssMatch.groupValues[1]
                val itemIndent = "$ssIndent    "
                val newTargetBlock = buildNewTargetSourceSetBlock(
                    script = script,
                    targetName = effectiveTargetName,
                    indent = itemIndent,
                    depExpression = depExpression
                )
                val updated = insertLineBeforeClosingBrace(script, ssClose, newTargetBlock, ssIndent)
                return GradleWriteResult(updated, updatedToml, depExpression, alreadyPresent = false)
            }
        }

        // 4. `sourceSets` does not exist yet -> insert inside `kotlin { ... }`
        val kotlinRe = Regex("""([ \t]*)kotlin\s*\{""")
        val ktMatch = kotlinRe.find(script)
        if (ktMatch != null) {
            val ktOpen = script.indexOf('{', ktMatch.range.first)
            val ktClose = findMatchingClosingBrace(script, ktOpen)
            if (ktClose > ktOpen) {
                val ktIndent = ktMatch.groupValues[1]
                val ssIndent = "$ktIndent    "
                val targetBlock = buildNewTargetSourceSetBlock(
                    script = script,
                    targetName = effectiveTargetName,
                    indent = "$ssIndent    ",
                    depExpression = depExpression
                )
                val ssWrapper = "${ssIndent}sourceSets {\n$targetBlock\n$ssIndent}"
                val updated = insertLineBeforeClosingBrace(script, ktClose, ssWrapper, ktIndent)
                return GradleWriteResult(updated, updatedToml, depExpression, alreadyPresent = false)
            }
        }

        val fallback = script.trimEnd() +
            "\n\nkotlin {\n    sourceSets {\n        $effectiveTargetName.dependencies {\n            $depExpression\n        }\n    }\n}\n"
        return GradleWriteResult(fallback, updatedToml, depExpression, alreadyPresent = false)
    }

    private fun resolveEffectiveSourceSetName(script: String, target: KmpTargetSourceSet): String {
        return when (target) {
            KmpTargetSourceSet.DESKTOP_MAIN -> {
                if (script.contains("jvmMain") && !script.contains("desktopMain")) "jvmMain" else "desktopMain"
            }
            KmpTargetSourceSet.WASM_JS_MAIN -> {
                if (script.contains("jsMain") && !script.contains("wasmJsMain")) "jsMain" else "wasmJsMain"
            }
            else -> target.sourceSetName
        }
    }

    private fun buildNewTargetSourceSetBlock(
        script: String,
        targetName: String,
        indent: String,
        depExpression: String
    ): String {
        val needsByGetting = targetName == "desktopMain" &&
            !Regex("""val\s+desktopMain\s+by\s+getting""").containsMatchIn(script)
        return if (needsByGetting) {
            "${indent}val $targetName by getting {\n$indent    dependencies {\n$indent        $depExpression\n$indent    }\n$indent}"
        } else {
            "$indent$targetName.dependencies {\n$indent    $depExpression\n$indent}"
        }
    }

    private fun insertLineBeforeClosingBrace(
        script: String,
        closeBraceIdx: Int,
        lineToInsert: String,
        closingBraceIndent: String
    ): String {
        var trimBefore = closeBraceIdx
        while (trimBefore > 0 && (script[trimBefore - 1] == ' ' || script[trimBefore - 1] == '\t')) {
            trimBefore--
        }
        val prefix = script.substring(0, trimBefore).trimEnd('\n')
        val suffix = script.substring(closeBraceIdx)
        return "$prefix\n$lineToInsert\n$closingBraceIndent$suffix"
    }

    private fun findMatchingClosingBrace(code: String, openBraceIndex: Int): Int {
        if (openBraceIndex < 0 || openBraceIndex >= code.length || code[openBraceIndex] != '{') return -1
        val sanitized = AutoImportEngine.stripCommentsAndStringsPreservingLines(code)
        var depth = 0
        for (i in openBraceIndex until sanitized.length) {
            when (sanitized[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun upsertTomlCatalogEntry(
        tomlContent: String,
        group: String,
        artifact: String,
        version: String
    ): Pair<String, String> {
        // Check if library coordinate already exists in [libraries]
        val existingLibs = GradleDependencyParser.parseProjectDependencies(
            mapOf("gradle/libs.versions.toml" to tomlContent)
        )
        val already = existingLibs.firstOrNull { it.group == group && it.artifact == artifact && !it.aliasName.isNullOrBlank() }
        if (already != null) {
            return tomlContent to already.aliasName!!
        }

        val groupPrefix = group.substringAfterLast('.').replace(Regex("[^A-Za-z0-9]"), "-")
        val cleanArt = artifact.replace(Regex("[^A-Za-z0-9-]"), "-")
        val alias = if (cleanArt.startsWith(groupPrefix, ignoreCase = true)) {
            cleanArt
        } else {
            "$groupPrefix-$cleanArt"
        }
        val verKey = alias
            .split('-')
            .filter { it.isNotEmpty() }
            .mapIndexed { idx, part ->
                if (idx == 0) part.lowercase() else part.lowercase().replaceFirstChar { it.uppercase() }
            }
            .joinToString("")
            .ifBlank { "libVersion" }

        val lines = tomlContent.lines().toMutableList()

        if (version.isNotEmpty()) {
            val verLine = "$verKey = \"$version\""
            val verSecIdx = lines.indexOfFirst { it.trim().equals("[versions]", ignoreCase = true) }
            if (verSecIdx >= 0) {
                if (lines.none { it.trim().startsWith("$verKey ") || it.trim().startsWith("$verKey=") }) {
                    var insertAt = verSecIdx + 1
                    while (insertAt < lines.size && !lines[insertAt].trim().startsWith("[")) {
                        insertAt++
                    }
                    while (insertAt > verSecIdx + 1 && lines[insertAt - 1].isBlank()) {
                        insertAt--
                    }
                    lines.add(insertAt, verLine)
                }
            } else {
                lines.add(0, "[versions]")
                lines.add(1, verLine)
                lines.add(2, "")
            }
        }

        val libEntryLine = if (version.isNotEmpty()) {
            "$alias = { module = \"$group:$artifact\", version.ref = \"$verKey\" }"
        } else {
            "$alias = { module = \"$group:$artifact\" }"
        }
        val libSecIdx = lines.indexOfFirst { it.trim().equals("[libraries]", ignoreCase = true) }
        if (libSecIdx >= 0) {
            var insertAt = libSecIdx + 1
            while (insertAt < lines.size && !lines[insertAt].trim().startsWith("[")) {
                insertAt++
            }
            while (insertAt > libSecIdx + 1 && lines[insertAt - 1].isBlank()) {
                insertAt--
            }
            lines.add(insertAt, libEntryLine)
        } else {
            if (lines.isNotEmpty() && lines.last().isNotBlank()) lines.add("")
            lines.add("[libraries]")
            lines.add(libEntryLine)
        }

        return lines.joinToString("\n") to alias
    }
}
