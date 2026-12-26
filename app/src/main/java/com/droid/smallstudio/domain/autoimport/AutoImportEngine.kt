package com.droid.smallstudio.domain.autoimport

enum class SymbolKind {
    CLASS,
    INTERFACE,
    OBJECT,
    ENUM,
    COMPOSABLE,
    FUNCTION,
    PROPERTY
}

enum class SymbolOrigin {
    PROJECT,
    JETPACK_COMPOSE,
    COMPOSE_MULTIPLATFORM,
    KOTLIN_STDLIB,
    ANDROID_SDK,
    EXTERNAL_LIBRARY
}

sealed class CursorImportAction {
    data class ImportedSingle(val symbol: SymbolEntry, val updatedCode: String) : CursorImportAction()
    data class Ambiguous(val ambiguousSymbol: AmbiguousSymbol) : CursorImportAction()
    data class AlreadyImported(val symbolName: String, val fqcn: String) : CursorImportAction()
    data class NotFound(val symbolName: String) : CursorImportAction()
    data object NoIdentifierAtCursor : CursorImportAction()
}

data class SymbolEntry(
    val simpleName: String,
    val packageName: String,
    val kind: SymbolKind,
    val origin: SymbolOrigin,
    val signatureHint: String = ""
) {
    val fqcn: String get() = "$packageName.$simpleName"
}

data class AmbiguousSymbol(
    val simpleName: String,
    val lineNumber: Int,
    val candidates: List<SymbolEntry>
)

data class AutoImportResult(
    val updatedCode: String,
    val addedImports: List<String>,
    val ambiguousSymbols: List<AmbiguousSymbol>
)

enum class TokenCategory {
    KEYWORD,
    ANNOTATION,
    STRING,
    COMMENT,
    NUMBER,
    TYPE_IDENTIFIER
}

data class SyntaxToken(
    val start: Int,
    val end: Int,
    val category: TokenCategory
)

class AutoImportEngine {

    private var composeMultiplatformEnabled: Boolean = false
    private val declaredLibraries = mutableListOf<DeclaredLibrary>()
    private val projectSymbols = mutableListOf<SymbolEntry>()
    private val catalogResolvedSymbols = mutableListOf<SymbolEntry>()
    private val localJarAarSymbols = mutableListOf<SymbolEntry>()
    private val externalDaemonSymbols = mutableListOf<SymbolEntry>()

    fun indexProjectFiles(
        kotlinFiles: Map<String, String>,
        gradleFiles: Map<String, String> = emptyMap(),
        externalSymbols: List<SymbolEntry> = emptyList(),
        catalogProvider: LibrarySymbolCatalog? = null,
        localArchiveSymbols: List<SymbolEntry> = emptyList()
    ) {
        projectSymbols.clear()
        catalogResolvedSymbols.clear()
        localJarAarSymbols.clear()
        externalDaemonSymbols.clear()
        declaredLibraries.clear()

        localJarAarSymbols.addAll(localArchiveSymbols)
        externalDaemonSymbols.addAll(externalSymbols)

        val parsedDeps = GradleDependencyParser.parseProjectDependencies(gradleFiles).toMutableSet()
        val usesComposePlugin = gradleFiles.values.any { text ->
            text.contains("org.jetbrains.kotlin.plugin.compose") ||
                text.contains("org.jetbrains.compose") ||
                text.contains("compose = true")
        }
        if (usesComposePlugin && parsedDeps.none { it.group.startsWith("androidx.compose") }) {
            parsedDeps.add(DeclaredLibrary("androidx.compose", "compose-bom", sourceFile = "build.gradle.kts"))
        }
        declaredLibraries.addAll(parsedDeps.sortedBy { it.coordinateKey })

        if (catalogProvider != null && parsedDeps.isNotEmpty()) {
            catalogResolvedSymbols.addAll(catalogProvider.resolveSymbolsForLibraries(parsedDeps))
        }

        composeMultiplatformEnabled =
            kotlinFiles.keys.any { it.contains("commonMain") || it.startsWith("composeApp/") } ||
                gradleFiles.values.any { content ->
                    content.contains("org.jetbrains.compose") ||
                        content.contains("composeMultiplatform") ||
                        content.contains("components.resources")
                }

        for ((_, rawCode) in kotlinFiles) {
            val pkg = extractPackageName(rawCode)
            if (pkg.isEmpty()) continue
            val sanitized = stripCommentsAndStringsPreservingLines(rawCode)
            val enumNames = ENUM_CLASS_REGEX.findAll(sanitized).map { it.groupValues[1] }.toSet()

            for (match in DECLARATION_REGEX.findAll(sanitized)) {
                val hasComposable = match.groupValues[1].isNotEmpty()
                val keyword = match.groupValues[2]
                val name = match.groupValues[3]
                if (name.isBlank() || KOTLIN_KEYWORDS.contains(name)) continue
                val kind = when {
                    enumNames.contains(name) -> SymbolKind.ENUM
                    hasComposable && keyword == "fun" -> SymbolKind.COMPOSABLE
                    keyword == "fun" -> SymbolKind.FUNCTION
                    keyword == "interface" -> SymbolKind.INTERFACE
                    keyword == "object" -> SymbolKind.OBJECT
                    else -> SymbolKind.CLASS
                }
                if (projectSymbols.none { it.packageName == pkg && it.simpleName == name }) {
                    projectSymbols.add(
                        SymbolEntry(
                            simpleName = name,
                            packageName = pkg,
                            kind = kind,
                            origin = SymbolOrigin.PROJECT,
                            signatureHint = if (kind == SymbolKind.COMPOSABLE) "@Composable" else keyword
                        )
                    )
                }
            }
        }
    }

    fun isComposeMultiplatformDetected(): Boolean = composeMultiplatformEnabled

    fun getIndexedSymbols(): List<SymbolEntry> {
        val combined = LinkedHashMap<String, SymbolEntry>()
        for (sym in projectSymbols) combined[sym.fqcn] = sym
        for (sym in localJarAarSymbols) combined.putIfAbsent(sym.fqcn, sym)
        for (sym in externalDaemonSymbols) combined.putIfAbsent(sym.fqcn, sym)
        for (sym in catalogResolvedSymbols) combined.putIfAbsent(sym.fqcn, sym)
        for (sym in BUILTIN_JETPACK_AND_ANDROID_SYMBOLS) combined.putIfAbsent(sym.fqcn, sym)
        if (composeMultiplatformEnabled) {
            for (sym in BUILTIN_CMP_SYMBOLS) combined.putIfAbsent(sym.fqcn, sym)
        }
        return combined.values.toList()
    }

    fun suggestCompletions(
        prefix: String,
        currentPackage: String,
        existingImports: Set<String> = emptySet(),
        limit: Int = 15
    ): List<SymbolEntry> {
        val trimmed = prefix.trim().removePrefix("@")
        if (trimmed.isEmpty()) return emptyList()

        return getIndexedSymbols()
            .filter { sym ->
                sym.packageName != currentPackage &&
                    (sym.simpleName.startsWith(trimmed, ignoreCase = true) ||
                        sym.simpleName.contains(trimmed, ignoreCase = true))
            }
            .sortedWith(
                compareBy<SymbolEntry>(
                    { !it.simpleName.startsWith(trimmed, ignoreCase = false) },
                    { !it.simpleName.startsWith(trimmed, ignoreCase = true) },
                    { originPriority(it.origin) },
                    { existingImports.contains(it.fqcn) },
                    { it.simpleName.length },
                    { it.fqcn }
                )
            )
            .take(limit)
    }

    fun insertImport(sourceCode: String, fqcn: String): String {
        val cleanFqcn = fqcn.trim().removePrefix("import ").trim()
        val lastDot = cleanFqcn.lastIndexOf('.')
        if (lastDot <= 0) return sourceCode
        val targetPkg = cleanFqcn.substring(0, lastDot)
        val currentPkg = extractPackageName(sourceCode)
        if (targetPkg == currentPkg) return sourceCode

        val lines = sourceCode.lines()
        val existingImportFqcns = lines
            .map { it.trim() }
            .filter { it.startsWith("import ") }
            .map { it.removePrefix("import ").trim() }

        if (existingImportFqcns.contains(cleanFqcn) || existingImportFqcns.contains("$targetPkg.*")) {
            return sourceCode
        }

        val updatedImports = (existingImportFqcns + cleanFqcn).distinct().sorted()
        return rebuildSourceWithImports(lines, updatedImports)
    }

    fun applyUnambiguousAutoImports(sourceCode: String): AutoImportResult {
        val currentPkg = extractPackageName(sourceCode)
        val lines = sourceCode.lines()
        val existingImports = lines
            .map { it.trim() }
            .filter { it.startsWith("import ") }
            .map { it.removePrefix("import ").trim() }

        val explicitlyImportedSimpleNames = existingImports
            .filter { !it.endsWith(".*") }
            .map { imp ->
                if (imp.contains(" as ")) {
                    imp.substringAfter(" as ").trim()
                } else {
                    imp.substringAfterLast('.')
                }
            }
            .toMutableSet()

        val wildcardPackages = existingImports
            .filter { it.endsWith(".*") }
            .map { it.removeSuffix(".*") }
            .toSet()

        val sanitized = stripCommentsAndStringsPreservingLines(sourceCode)
        val locallyDeclaredNames = extractLocallyDeclaredNames(sanitized)

        val symbolsByName = getIndexedSymbols().groupBy { it.simpleName }
        val addedFqcns = mutableListOf<String>()
        val ambiguousList = mutableListOf<AmbiguousSymbol>()
        val seenTokens = mutableSetOf<String>()

        val sanitizedLines = sanitized.lines()
        for ((idx, line) in sanitizedLines.withIndex()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("package ") || trimmed.startsWith("import ")) continue

            for (match in IDENTIFIER_USAGE_REGEX.findAll(line)) {
                val ident = match.groupValues[1]
                if (ident.isEmpty() ||
                    KOTLIN_KEYWORDS.contains(ident) ||
                    KOTLIN_DEFAULT_IMPORTS.contains(ident) ||
                    locallyDeclaredNames.contains(ident) ||
                    explicitlyImportedSimpleNames.contains(ident) ||
                    !seenTokens.add(ident)
                ) {
                    continue
                }

                val allCandidates = symbolsByName[ident].orEmpty()
                if (allCandidates.isEmpty()) continue

                // Already satisfied by current package or wildcard import
                if (allCandidates.any { it.packageName == currentPkg || wildcardPackages.contains(it.packageName) }) {
                    continue
                }

                val distinctCandidates = allCandidates.distinctBy { it.fqcn }
                if (distinctCandidates.size == 1) {
                    val chosen = distinctCandidates.first()
                    addedFqcns.add(chosen.fqcn)
                    explicitlyImportedSimpleNames.add(chosen.simpleName)
                } else if (distinctCandidates.size > 1) {
                    ambiguousList.add(
                        AmbiguousSymbol(
                            simpleName = ident,
                            lineNumber = idx + 1,
                            candidates = distinctCandidates
                        )
                    )
                }
            }
        }

        // Detect implicit Kotlin operator imports (e.g. `val/var x by remember { ... }` -> getValue / setValue)
        for (implicitFqcn in extractImplicitOperatorImports(sanitized)) {
            val impPkg = implicitFqcn.substringBeforeLast('.')
            val impSimple = implicitFqcn.substringAfterLast('.')
            if (impPkg == currentPkg ||
                wildcardPackages.contains(impPkg) ||
                existingImports.contains(implicitFqcn) ||
                explicitlyImportedSimpleNames.contains(impSimple)
            ) {
                continue
            }
            if (!addedFqcns.contains(implicitFqcn)) {
                addedFqcns.add(implicitFqcn)
                explicitlyImportedSimpleNames.add(impSimple)
            }
        }

        var updated = sourceCode
        for (fqcn in addedFqcns.sorted()) {
            updated = insertImport(updated, fqcn)
        }
        return AutoImportResult(
            updatedCode = updated,
            addedImports = addedFqcns.sorted(),
            ambiguousSymbols = ambiguousList
        )
    }

    fun optimizeImports(sourceCode: String): String {
        val lines = sourceCode.lines()
        val existingImports = lines
            .map { it.trim() }
            .filter { it.startsWith("import ") }
            .map { it.removePrefix("import ").trim() }
            .distinct()

        if (existingImports.isEmpty()) return sourceCode

        val sanitizedLines = stripCommentsAndStringsPreservingLines(sourceCode).lines()
        val bodyWithoutHeader = sanitizedLines
            .filter { line ->
                val t = line.trim()
                !t.startsWith("package ") && !t.startsWith("import ")
            }
            .joinToString("\n")

        val usedIdentifiers = IDENTIFIER_USAGE_REGEX
            .findAll(bodyWithoutHeader)
            .map { it.groupValues[1] }
            .toSet()
        val requiredImplicitImports = extractImplicitOperatorImports(bodyWithoutHeader)

        val keptImports = existingImports
            .filter { imp ->
                when {
                    imp.endsWith(".*") -> true
                    requiredImplicitImports.contains(imp) -> true
                    imp.contains(" as ") -> {
                        val alias = imp.substringAfter(" as ").trim()
                        usedIdentifiers.contains(alias)
                    }
                    else -> {
                        val simple = imp.substringAfterLast('.')
                        usedIdentifiers.contains(simple)
                    }
                }
            }
            .sorted()

        return rebuildSourceWithImports(lines, keptImports)
    }

    fun extractComposablePreviews(sourceCode: String): List<String> {
        val sanitized = stripCommentsAndStringsPreservingLines(sourceCode)
        val previewMatches = PREVIEW_COMPOSABLE_REGEX.findAll(sanitized).map { it.groupValues[1] }.toList()
        if (previewMatches.isNotEmpty()) return previewMatches.distinct()
        return COMPOSABLE_FUN_REGEX.findAll(sanitized).map { it.groupValues[1] }.distinct().toList()
    }

    fun getDeclaredLibraries(): List<DeclaredLibrary> = declaredLibraries.toList()

    fun inspectSymbolAtCursor(sourceCode: String, cursorOffset: Int): CursorImportAction {
        if (sourceCode.isEmpty()) return CursorImportAction.NoIdentifierAtCursor
        val clamped = cursorOffset.coerceIn(0, sourceCode.length)
        var start = clamped
        while (start > 0 && (sourceCode[start - 1].isLetterOrDigit() || sourceCode[start - 1] == '_')) {
            start--
        }
        var end = clamped
        while (end < sourceCode.length && (sourceCode[end].isLetterOrDigit() || sourceCode[end] == '_')) {
            end++
        }
        if (start >= end) return CursorImportAction.NoIdentifierAtCursor
        val ident = sourceCode.substring(start, end)
        if (KOTLIN_KEYWORDS.contains(ident) || KOTLIN_DEFAULT_IMPORTS.contains(ident)) {
            return CursorImportAction.NoIdentifierAtCursor
        }

        val currentPkg = extractPackageName(sourceCode)
        val existingImports = sourceCode.lines()
            .map { it.trim() }
            .filter { it.startsWith("import ") }
            .map { it.removePrefix("import ").trim() }

        val directAlready = existingImports.firstOrNull { imp ->
            !imp.endsWith(".*") && imp.substringAfter(" as ", imp).substringAfterLast('.') == ident
        }
        if (directAlready != null) {
            return CursorImportAction.AlreadyImported(ident, directAlready)
        }

        val wildcardPkgs = existingImports
            .filter { it.endsWith(".*") }
            .map { it.removeSuffix(".*") }
            .toSet()

        val candidates = getIndexedSymbols()
            .filter { it.simpleName == ident }
            .distinctBy { it.fqcn }

        if (candidates.isEmpty()) {
            return CursorImportAction.NotFound(ident)
        }
        val samePkgOrWildcard = candidates.firstOrNull {
            it.packageName == currentPkg || wildcardPkgs.contains(it.packageName)
        }
        if (samePkgOrWildcard != null) {
            return CursorImportAction.AlreadyImported(ident, samePkgOrWildcard.fqcn)
        }

        return if (candidates.size == 1) {
            val chosen = candidates.first()
            CursorImportAction.ImportedSingle(
                symbol = chosen,
                updatedCode = insertImport(sourceCode, chosen.fqcn)
            )
        } else {
            val lineNum = sourceCode.substring(0, start).count { it == '\n' } + 1
            CursorImportAction.Ambiguous(
                AmbiguousSymbol(
                    simpleName = ident,
                    lineNumber = lineNum,
                    candidates = candidates
                )
            )
        }
    }

    private fun extractPackageName(sourceCode: String): String {
        val match = PACKAGE_REGEX.find(sourceCode)
        return match?.groupValues?.get(1)?.trim().orEmpty()
    }

    private fun extractLocallyDeclaredNames(sanitizedCode: String): Set<String> {
        val names = mutableSetOf<String>()
        for (match in DECLARATION_REGEX.findAll(sanitizedCode)) {
            val name = match.groupValues[3]
            if (name.isNotBlank()) names.add(name)
        }
        return names
    }

    private fun rebuildSourceWithImports(lines: List<String>, sortedImports: List<String>): String {
        val pkgIndex = lines.indexOfFirst { it.trim().startsWith("package ") }
        val nonImportLines = mutableListOf<String>()
        for ((index, line) in lines.withIndex()) {
            if (index == pkgIndex || !line.trim().startsWith("import ")) {
                nonImportLines.add(line)
            }
        }

        val result = mutableListOf<String>()
        if (pkgIndex >= 0) {
            // Keep lines up to and including package declaration
            var cursor = 0
            while (cursor < nonImportLines.size) {
                val line = nonImportLines[cursor]
                result.add(line)
                cursor++
                if (line.trim().startsWith("package ")) break
            }
            while (cursor < nonImportLines.size && nonImportLines[cursor].isBlank()) {
                cursor++
            }
            if (sortedImports.isNotEmpty()) {
                result.add("")
                for (imp in sortedImports) {
                    result.add("import $imp")
                }
            }
            if (cursor < nonImportLines.size) {
                result.add("")
                while (cursor < nonImportLines.size) {
                    result.add(nonImportLines[cursor])
                    cursor++
                }
            }
        } else {
            var cursor = 0
            while (cursor < nonImportLines.size && nonImportLines[cursor].isBlank()) {
                cursor++
            }
            if (sortedImports.isNotEmpty()) {
                for (imp in sortedImports) {
                    result.add("import $imp")
                }
                if (cursor < nonImportLines.size) {
                    result.add("")
                }
            }
            while (cursor < nonImportLines.size) {
                result.add(nonImportLines[cursor])
                cursor++
            }
        }
        return result.joinToString("\n")
    }

    private fun originPriority(origin: SymbolOrigin): Int = when (origin) {
        SymbolOrigin.PROJECT -> 0
        SymbolOrigin.JETPACK_COMPOSE -> 1
        SymbolOrigin.COMPOSE_MULTIPLATFORM -> 2
        SymbolOrigin.EXTERNAL_LIBRARY -> 3
        SymbolOrigin.KOTLIN_STDLIB -> 4
        SymbolOrigin.ANDROID_SDK -> 5
    }

    companion object {
        private val PACKAGE_REGEX = Regex("""^\s*package\s+([A-Za-z0-9_.]+)""", RegexOption.MULTILINE)
        private val ENUM_CLASS_REGEX = Regex("""\benum\s+class\s+([A-Za-z_][A-Za-z0-9_]*)""")
        private val DECLARATION_REGEX = Regex(
            """(?:(@Composable)\s+)?(?:public\s+|internal\s+|private\s+|open\s+|abstract\s+|sealed\s+|data\s+|enum\s+|suspend\s+)*\b(class|interface|object|fun)\s+([A-Za-z_][A-Za-z0-9_]*)"""
        )
        private val PREVIEW_COMPOSABLE_REGEX = Regex(
            """@(?:Preview|Composable)\s+@(?:Composable|Preview)(?:\([^)]*\))?\s+(?:private\s+|internal\s+|public\s+)?fun\s+([A-Za-z_][A-Za-z0-9_]*)"""
        )
        private val COMPOSABLE_FUN_REGEX = Regex(
            """@Composable\s+(?:private\s+|internal\s+|public\s+)?fun\s+([A-Za-z_][A-Za-z0-9_]*)"""
        )
        private val IDENTIFIER_USAGE_REGEX = Regex("""@?([A-Za-z_][A-Za-z0-9_]*)""")
        private val DELEGATE_PROPERTY_REGEX = Regex(
            """\b(val|var)\s+[A-Za-z_][A-Za-z0-9_]*\s*(?::\s*[^=\n]+?)?\s*\bby\s+([^\n]+)"""
        )
        private val COMPOSE_DELEGATE_HINT_REGEX = Regex(
            """\b(remember|rememberSaveable|rememberUpdatedState|mutableStateOf|mutableIntStateOf|mutableFloatStateOf|mutableLongStateOf|mutableDoubleStateOf|derivedStateOf|produceState|collectAsState|collectAsStateWithLifecycle|animate[A-Za-z0-9_]*AsState|State|MutableState)\b"""
        )
        private val STDLIB_DELEGATE_REGEX = Regex("""^\s*(lazy\b|Delegates\.)""")

        internal fun extractImplicitOperatorImports(sanitizedCode: String): Set<String> {
            val required = linkedSetOf<String>()
            val isComposeContext = sanitizedCode.contains("@Composable") ||
                sanitizedCode.contains("androidx.compose.") ||
                COMPOSE_DELEGATE_HINT_REGEX.containsMatchIn(sanitizedCode)

            for (match in DELEGATE_PROPERTY_REGEX.findAll(sanitizedCode)) {
                val keyword = match.groupValues[1] // "val" or "var"
                val delegateExpr = match.groupValues[2].trim()
                if (STDLIB_DELEGATE_REGEX.containsMatchIn(delegateExpr)) {
                    continue
                }
                if (COMPOSE_DELEGATE_HINT_REGEX.containsMatchIn(delegateExpr) || isComposeContext) {
                    required.add("androidx.compose.runtime.getValue")
                    if (keyword == "var") {
                        required.add("androidx.compose.runtime.setValue")
                    }
                }
            }
            return required
        }

        internal val KOTLIN_KEYWORDS = setOf(
            "package", "import", "class", "interface", "object", "fun", "val", "var",
            "data", "sealed", "enum", "open", "abstract", "override", "private", "protected",
            "internal", "public", "suspend", "inline", "noinline", "crossinline", "reified",
            "if", "else", "when", "for", "while", "do", "return", "break", "continue",
            "throw", "try", "catch", "finally", "true", "false", "null", "this", "super",
            "is", "in", "as", "by", "where", "init", "constructor", "companion", "typealias",
            "const", "lateinit"
        )

        private val KOTLIN_DEFAULT_IMPORTS = setOf(
            "Any", "Unit", "Nothing", "String", "CharSequence", "Int", "Long", "Float",
            "Double", "Boolean", "Byte", "Short", "Char", "List", "MutableList", "Map",
            "MutableMap", "Set", "MutableSet", "Pair", "Triple", "Array", "IntArray",
            "FloatArray", "ByteArray", "Result", "Throwable", "Exception", "RuntimeException",
            "IllegalArgumentException", "IllegalStateException", "listOf", "mutableListOf",
            "emptyList", "mapOf", "mutableMapOf", "emptyMap", "setOf", "mutableSetOf",
            "emptySet", "println", "print", "require", "check", "error", "lazy", "let",
            "also", "apply", "run", "with", "to"
        )

        internal fun stripCommentsAndStringsPreservingLines(code: String): String {
            val sb = StringBuilder(code.length)
            var i = 0
            val n = code.length
            while (i < n) {
                if (i + 1 < n && code[i] == '/' && code[i + 1] == '/') {
                    while (i < n && code[i] != '\n') {
                        sb.append(' ')
                        i++
                    }
                } else if (i + 1 < n && code[i] == '/' && code[i + 1] == '*') {
                    sb.append("  ")
                    i += 2
                    while (i < n && !(i + 1 < n && code[i] == '*' && code[i + 1] == '/')) {
                        sb.append(if (code[i] == '\n') '\n' else ' ')
                        i++
                    }
                    if (i + 1 < n) {
                        sb.append("  ")
                        i += 2
                    }
                } else if (i + 2 < n && code[i] == '"' && code[i + 1] == '"' && code[i + 2] == '"') {
                    sb.append("   ")
                    i += 3
                    while (i < n && !(i + 2 < n && code[i] == '"' && code[i + 1] == '"' && code[i + 2] == '"')) {
                        sb.append(if (code[i] == '\n') '\n' else ' ')
                        i++
                    }
                    if (i + 2 < n) {
                        sb.append("   ")
                        i += 3
                    }
                } else if (code[i] == '"') {
                    sb.append(' ')
                    i++
                    while (i < n && code[i] != '"' && code[i] != '\n') {
                        if (code[i] == '\\' && i + 1 < n) {
                            sb.append("  ")
                            i += 2
                        } else {
                            sb.append(' ')
                            i++
                        }
                    }
                    if (i < n && code[i] == '"') {
                        sb.append(' ')
                        i++
                    }
                } else {
                    sb.append(code[i])
                    i++
                }
            }
            return sb.toString()
        }

        private fun composeSym(name: String, pkg: String, kind: SymbolKind, hint: String = "") =
            SymbolEntry(name, pkg, kind, SymbolOrigin.JETPACK_COMPOSE, hint)

        private val BUILTIN_JETPACK_AND_ANDROID_SYMBOLS = listOf(
            // Compose Runtime
            composeSym("Composable", "androidx.compose.runtime", SymbolKind.CLASS, "@Composable"),
            composeSym("remember", "androidx.compose.runtime", SymbolKind.FUNCTION, "remember { ... }"),
            composeSym("rememberSaveable", "androidx.compose.runtime.saveable", SymbolKind.FUNCTION, "rememberSaveable { ... }"),
            composeSym("mutableStateOf", "androidx.compose.runtime", SymbolKind.FUNCTION, "mutableStateOf(value)"),
            composeSym("mutableIntStateOf", "androidx.compose.runtime", SymbolKind.FUNCTION, "mutableIntStateOf(0)"),
            composeSym("mutableFloatStateOf", "androidx.compose.runtime", SymbolKind.FUNCTION, "mutableFloatStateOf(0f)"),
            composeSym("mutableLongStateOf", "androidx.compose.runtime", SymbolKind.FUNCTION, "mutableLongStateOf(0L)"),
            composeSym("mutableDoubleStateOf", "androidx.compose.runtime", SymbolKind.FUNCTION, "mutableDoubleStateOf(0.0)"),
            composeSym("mutableStateListOf", "androidx.compose.runtime", SymbolKind.FUNCTION, "mutableStateListOf(...)"),
            composeSym("mutableStateMapOf", "androidx.compose.runtime", SymbolKind.FUNCTION, "mutableStateMapOf(...)"),
            composeSym("derivedStateOf", "androidx.compose.runtime", SymbolKind.FUNCTION, "derivedStateOf { ... }"),
            composeSym("produceState", "androidx.compose.runtime", SymbolKind.COMPOSABLE, "produceState(initialValue) { ... }"),
            composeSym("rememberCoroutineScope", "androidx.compose.runtime", SymbolKind.COMPOSABLE, "rememberCoroutineScope()"),
            composeSym("rememberUpdatedState", "androidx.compose.runtime", SymbolKind.COMPOSABLE, "rememberUpdatedState(value)"),
            composeSym("snapshotFlow", "androidx.compose.runtime", SymbolKind.FUNCTION, "snapshotFlow { ... }"),
            composeSym("State", "androidx.compose.runtime", SymbolKind.INTERFACE),
            composeSym("MutableState", "androidx.compose.runtime", SymbolKind.INTERFACE),
            composeSym("LaunchedEffect", "androidx.compose.runtime", SymbolKind.COMPOSABLE, "@Composable LaunchedEffect(key)"),
            composeSym("DisposableEffect", "androidx.compose.runtime", SymbolKind.COMPOSABLE, "@Composable DisposableEffect(key)"),
            composeSym("SideEffect", "androidx.compose.runtime", SymbolKind.COMPOSABLE, "@Composable SideEffect"),
            composeSym("CompositionLocalProvider", "androidx.compose.runtime", SymbolKind.COMPOSABLE),
            composeSym("collectAsState", "androidx.compose.runtime", SymbolKind.FUNCTION),
            composeSym("getValue", "androidx.compose.runtime", SymbolKind.FUNCTION),
            composeSym("setValue", "androidx.compose.runtime", SymbolKind.FUNCTION),

            // Compose UI & Units & Graphics
            composeSym("Modifier", "androidx.compose.ui", SymbolKind.OBJECT),
            composeSym("Alignment", "androidx.compose.ui", SymbolKind.INTERFACE),
            composeSym("Dp", "androidx.compose.ui.unit", SymbolKind.CLASS),
            composeSym("dp", "androidx.compose.ui.unit", SymbolKind.PROPERTY),
            composeSym("sp", "androidx.compose.ui.unit", SymbolKind.PROPERTY),
            composeSym("em", "androidx.compose.ui.unit", SymbolKind.PROPERTY),
            composeSym("Color", "androidx.compose.ui.graphics", SymbolKind.CLASS),
            composeSym("Brush", "androidx.compose.ui.graphics", SymbolKind.CLASS),
            composeSym("LocalContext", "androidx.compose.ui.platform", SymbolKind.PROPERTY),
            composeSym("LocalDensity", "androidx.compose.ui.platform", SymbolKind.PROPERTY),
            composeSym("LocalFocusManager", "androidx.compose.ui.platform", SymbolKind.PROPERTY),
            composeSym("FocusRequester", "androidx.compose.ui.focus", SymbolKind.CLASS),
            composeSym("focusRequester", "androidx.compose.ui.focus", SymbolKind.FUNCTION),
            composeSym("onFocusChanged", "androidx.compose.ui.focus", SymbolKind.FUNCTION),
            composeSym("clip", "androidx.compose.ui.draw", SymbolKind.FUNCTION),
            composeSym("clipToBounds", "androidx.compose.ui.draw", SymbolKind.FUNCTION),
            composeSym("Preview", "androidx.compose.ui.tooling.preview", SymbolKind.CLASS, "@Preview"),

            // Compose Foundation & Layout
            composeSym("Column", "androidx.compose.foundation.layout", SymbolKind.COMPOSABLE),
            composeSym("Row", "androidx.compose.foundation.layout", SymbolKind.COMPOSABLE),
            composeSym("Box", "androidx.compose.foundation.layout", SymbolKind.COMPOSABLE),
            composeSym("BoxWithConstraints", "androidx.compose.foundation.layout", SymbolKind.COMPOSABLE),
            composeSym("Spacer", "androidx.compose.foundation.layout", SymbolKind.COMPOSABLE),
            composeSym("Arrangement", "androidx.compose.foundation.layout", SymbolKind.OBJECT),
            composeSym("PaddingValues", "androidx.compose.foundation.layout", SymbolKind.INTERFACE),
            composeSym("padding", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("safeDrawingPadding", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("statusBarsPadding", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("navigationBarsPadding", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("systemBarsPadding", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("imePadding", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("wrapContentSize", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("wrapContentWidth", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("wrapContentHeight", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("offset", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("aspectRatio", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("AnimatedVisibility", "androidx.compose.animation", SymbolKind.COMPOSABLE),
            composeSym("AnimatedContent", "androidx.compose.animation", SymbolKind.COMPOSABLE),
            composeSym("Crossfade", "androidx.compose.animation", SymbolKind.COMPOSABLE),
            composeSym("fadeIn", "androidx.compose.animation", SymbolKind.FUNCTION),
            composeSym("fadeOut", "androidx.compose.animation", SymbolKind.FUNCTION),
            composeSym("expandVertically", "androidx.compose.animation", SymbolKind.FUNCTION),
            composeSym("shrinkVertically", "androidx.compose.animation", SymbolKind.FUNCTION),
            composeSym("animateFloatAsState", "androidx.compose.animation.core", SymbolKind.COMPOSABLE),
            composeSym("animateDpAsState", "androidx.compose.animation.core", SymbolKind.COMPOSABLE),
            composeSym("animateIntAsState", "androidx.compose.animation.core", SymbolKind.COMPOSABLE),
            composeSym("animateColorAsState", "androidx.compose.animation", SymbolKind.COMPOSABLE),
            composeSym("collectAsStateWithLifecycle", "androidx.lifecycle.compose", SymbolKind.COMPOSABLE),
            composeSym("fillMaxSize", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("fillMaxWidth", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("fillMaxHeight", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("size", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("width", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("height", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("widthIn", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("heightIn", "androidx.compose.foundation.layout", SymbolKind.FUNCTION),
            composeSym("LazyColumn", "androidx.compose.foundation.lazy", SymbolKind.COMPOSABLE),
            composeSym("LazyRow", "androidx.compose.foundation.lazy", SymbolKind.COMPOSABLE),
            composeSym("items", "androidx.compose.foundation.lazy", SymbolKind.FUNCTION),
            composeSym("rememberLazyListState", "androidx.compose.foundation.lazy", SymbolKind.FUNCTION),
            composeSym("LazyVerticalGrid", "androidx.compose.foundation.lazy.grid", SymbolKind.COMPOSABLE),
            composeSym("GridCells", "androidx.compose.foundation.lazy.grid", SymbolKind.INTERFACE),
            composeSym("rememberScrollState", "androidx.compose.foundation", SymbolKind.FUNCTION),
            composeSym("verticalScroll", "androidx.compose.foundation", SymbolKind.FUNCTION),
            composeSym("horizontalScroll", "androidx.compose.foundation", SymbolKind.FUNCTION),
            composeSym("background", "androidx.compose.foundation", SymbolKind.FUNCTION),
            composeSym("border", "androidx.compose.foundation", SymbolKind.FUNCTION),
            composeSym("clickable", "androidx.compose.foundation", SymbolKind.FUNCTION),
            composeSym("RoundedCornerShape", "androidx.compose.foundation.shape", SymbolKind.CLASS),
            composeSym("CircleShape", "androidx.compose.foundation.shape", SymbolKind.PROPERTY),
            composeSym("BasicTextField", "androidx.compose.foundation.text", SymbolKind.COMPOSABLE),

            // Compose Material 3
            composeSym("Scaffold", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("Surface", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("Text", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("Button", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("FilledTonalButton", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("OutlinedButton", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("TextButton", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("IconButton", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("FloatingActionButton", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("Card", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("ElevatedCard", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("OutlinedCard", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("OutlinedTextField", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("TextField", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("Checkbox", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("Switch", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("HorizontalDivider", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("VerticalDivider", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("TopAppBar", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("NavigationBar", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("NavigationBarItem", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("NavigationRail", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("NavigationRailItem", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("AlertDialog", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("DropdownMenu", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("DropdownMenuItem", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("FilterChip", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("AssistChip", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("SingleChoiceSegmentedButtonRow", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("SegmentedButton", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("TooltipBox", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("PlainTooltip", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("SnackbarHost", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("SnackbarHostState", "androidx.compose.material3", SymbolKind.CLASS),
            composeSym("Icon", "androidx.compose.material3", SymbolKind.COMPOSABLE),
            composeSym("MaterialTheme", "androidx.compose.material3", SymbolKind.OBJECT),

            // Lifecycle & Coroutines & Android SDK
            SymbolEntry("ViewModel", "androidx.lifecycle", SymbolKind.CLASS, SymbolOrigin.ANDROID_SDK),
            SymbolEntry("viewModelScope", "androidx.lifecycle", SymbolKind.PROPERTY, SymbolOrigin.ANDROID_SDK),
            SymbolEntry("collectAsStateWithLifecycle", "androidx.lifecycle.compose", SymbolKind.FUNCTION, SymbolOrigin.JETPACK_COMPOSE),
            SymbolEntry("Flow", "kotlinx.coroutines.flow", SymbolKind.INTERFACE, SymbolOrigin.KOTLIN_STDLIB),
            SymbolEntry("StateFlow", "kotlinx.coroutines.flow", SymbolKind.INTERFACE, SymbolOrigin.KOTLIN_STDLIB),
            SymbolEntry("MutableStateFlow", "kotlinx.coroutines.flow", SymbolKind.INTERFACE, SymbolOrigin.KOTLIN_STDLIB),
            SymbolEntry("Dispatchers", "kotlinx.coroutines", SymbolKind.OBJECT, SymbolOrigin.KOTLIN_STDLIB),
            SymbolEntry("withContext", "kotlinx.coroutines", SymbolKind.FUNCTION, SymbolOrigin.KOTLIN_STDLIB),
            SymbolEntry("launch", "kotlinx.coroutines", SymbolKind.FUNCTION, SymbolOrigin.KOTLIN_STDLIB),
            SymbolEntry("delay", "kotlinx.coroutines", SymbolKind.FUNCTION, SymbolOrigin.KOTLIN_STDLIB),
            SymbolEntry("Context", "android.content", SymbolKind.CLASS, SymbolOrigin.ANDROID_SDK),
            SymbolEntry("Intent", "android.content", SymbolKind.CLASS, SymbolOrigin.ANDROID_SDK),
            SymbolEntry("Uri", "android.net", SymbolKind.CLASS, SymbolOrigin.ANDROID_SDK),
            SymbolEntry("Bundle", "android.os", SymbolKind.CLASS, SymbolOrigin.ANDROID_SDK),
            SymbolEntry("Log", "android.util", SymbolKind.CLASS, SymbolOrigin.ANDROID_SDK),
            SymbolEntry("UUID", "java.util", SymbolKind.CLASS, SymbolOrigin.KOTLIN_STDLIB)
        )

        private val BUILTIN_CMP_SYMBOLS = listOf(
            SymbolEntry(
                "painterResource",
                "org.jetbrains.compose.resources",
                SymbolKind.COMPOSABLE,
                SymbolOrigin.COMPOSE_MULTIPLATFORM,
                "CMP painterResource(Res.drawable.*)"
            ),
            SymbolEntry(
                "stringResource",
                "org.jetbrains.compose.resources",
                SymbolKind.COMPOSABLE,
                SymbolOrigin.COMPOSE_MULTIPLATFORM,
                "CMP stringResource(Res.string.*)"
            ),
            SymbolEntry(
                "vectorResource",
                "org.jetbrains.compose.resources",
                SymbolKind.COMPOSABLE,
                SymbolOrigin.COMPOSE_MULTIPLATFORM
            ),
            SymbolEntry(
                "DrawableResource",
                "org.jetbrains.compose.resources",
                SymbolKind.CLASS,
                SymbolOrigin.COMPOSE_MULTIPLATFORM
            ),
            SymbolEntry(
                "Preview",
                "org.jetbrains.compose.ui.tooling.preview",
                SymbolKind.CLASS,
                SymbolOrigin.COMPOSE_MULTIPLATFORM,
                "CMP @Preview"
            )
        )
    }
}

object KotlinSyntaxHighlighter {
    fun tokenize(code: String): List<SyntaxToken> {
        val tokens = mutableListOf<SyntaxToken>()
        var i = 0
        val n = code.length

        while (i < n) {
            when {
                // Line comment
                i + 1 < n && code[i] == '/' && code[i + 1] == '/' -> {
                    val start = i
                    while (i < n && code[i] != '\n') i++
                    tokens.add(SyntaxToken(start, i, TokenCategory.COMMENT))
                }
                // Block comment
                i + 1 < n && code[i] == '/' && code[i + 1] == '*' -> {
                    val start = i
                    i += 2
                    while (i < n && !(i + 1 < n && code[i] == '*' && code[i + 1] == '/')) i++
                    if (i + 1 < n) i += 2
                    tokens.add(SyntaxToken(start, i, TokenCategory.COMMENT))
                }
                // Raw triple-quoted string
                i + 2 < n && code[i] == '"' && code[i + 1] == '"' && code[i + 2] == '"' -> {
                    val start = i
                    i += 3
                    while (i < n && !(i + 2 < n && code[i] == '"' && code[i + 1] == '"' && code[i + 2] == '"')) i++
                    if (i + 2 < n) i += 3
                    tokens.add(SyntaxToken(start, i, TokenCategory.STRING))
                }
                // Regular string
                code[i] == '"' -> {
                    val start = i
                    i++
                    while (i < n && code[i] != '"' && code[i] != '\n') {
                        i += if (code[i] == '\\' && i + 1 < n) 2 else 1
                    }
                    if (i < n && code[i] == '"') i++
                    tokens.add(SyntaxToken(start, i, TokenCategory.STRING))
                }
                // Annotation
                code[i] == '@' && i + 1 < n && (code[i + 1].isLetter() || code[i + 1] == '_') -> {
                    val start = i
                    i++
                    while (i < n && (code[i].isLetterOrDigit() || code[i] == '_')) i++
                    tokens.add(SyntaxToken(start, i, TokenCategory.ANNOTATION))
                }
                // Number literal
                code[i].isDigit() && (i == 0 || !code[i - 1].isLetterOrDigit()) -> {
                    val start = i
                    while (i < n && (code[i].isLetterOrDigit() || code[i] == '.' || code[i] == '_')) i++
                    tokens.add(SyntaxToken(start, i, TokenCategory.NUMBER))
                }
                // Identifier or Keyword
                code[i].isLetter() || code[i] == '_' -> {
                    val start = i
                    while (i < n && (code[i].isLetterOrDigit() || code[i] == '_')) i++
                    val word = code.substring(start, i)
                    when {
                        AutoImportEngine.KOTLIN_KEYWORDS.contains(word) ->
                            tokens.add(SyntaxToken(start, i, TokenCategory.KEYWORD))
                        word.first().isUpperCase() ->
                            tokens.add(SyntaxToken(start, i, TokenCategory.TYPE_IDENTIFIER))
                    }
                }
                else -> i++
            }
        }
        return tokens
    }
}
