package com.droid.smallstudio.domain.autoimport

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import org.json.JSONObject

data class DeclaredLibrary(
    val group: String,
    val artifact: String,
    val version: String? = null,
    val aliasName: String? = null,
    val sourceFile: String = ""
) {
    val coordinateKey: String get() = "$group:$artifact"
}

interface LibrarySymbolCatalog {
    fun resolveSymbolsForLibraries(libraries: Set<DeclaredLibrary>): List<SymbolEntry>
}

/**
 * Parses gradle/libs.versions.toml ([versions], [libraries], [bundles]) AND all
 * build.gradle.kts / build.gradle files to discover every library configured in the project.
 */
object GradleDependencyParser {

    private val SECTION_HEADER_RE = Regex("""^\s*\[([A-Za-z0-9_.-]+)]\s*$""")
    private val KEY_VALUE_RE = Regex("""^\s*([A-Za-z0-9_.-]+)\s*=\s*(.+)$""")
    private val TOML_FIELD_RE = Regex("""([A-Za-z0-9_.-]+)\s*=\s*"([^"]*)"""")
    private val BUNDLE_ARRAY_ITEM_RE = Regex(""""([^"]+)"""")

    private val VAL_VERSION_RE = Regex("""\b(?:val|var|def)\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*["']([^"']+)["']""")
    private val DIRECT_COORD_RE = Regex(
        """\b(?:implementation|api|compileOnly|runtimeOnly|debugImplementation|releaseImplementation|testImplementation|androidTestImplementation|ksp|kapt|platform)\s*\(?\s*["']([A-Za-z0-9_.-]+):([A-Za-z0-9_.-]+)(?::([^"']+))?["']"""
    )
    private val NAMED_COORD_RE = Regex(
        """group\s*=\s*["']([^"']+)["']\s*,\s*name\s*=\s*["']([^"']+)["'](?:\s*,\s*version\s*=\s*["']([^"']+)["'])?"""
    )
    private val LIBS_ACCESSOR_RE = Regex("""\blibs\.([A-Za-z0-9_.]+)""")
    private val CMP_DSL_MAP = mapOf(
        "compose.runtime" to ("androidx.compose.runtime" to "runtime"),
        "compose.foundation" to ("androidx.compose.foundation" to "foundation"),
        "compose.material3" to ("androidx.compose.material3" to "material3"),
        "compose.material" to ("androidx.compose.material" to "material"),
        "compose.ui" to ("androidx.compose.ui" to "ui"),
        "compose.animation" to ("androidx.compose.animation" to "animation"),
        "compose.materialIconsExtended" to ("androidx.compose.material" to "material-icons-extended"),
        "compose.components.resources" to ("org.jetbrains.compose.components" to "components-resources")
    )

    fun parseProjectDependencies(gradleAndTomlFiles: Map<String, String>): Set<DeclaredLibrary> {
        val versionsMap = mutableMapOf<String, String>()
        val catalogByAlias = LinkedHashMap<String, DeclaredLibrary>()
        val catalogByAccessor = LinkedHashMap<String, DeclaredLibrary>()
        val bundlesByAccessor = LinkedHashMap<String, List<String>>()
        val discovered = LinkedHashMap<String, DeclaredLibrary>()

        // 1. Parse all *.versions.toml catalogs first
        for ((filePath, content) in gradleAndTomlFiles) {
            if (!filePath.endsWith(".toml")) continue
            var section = ""
            for (rawLine in content.lines()) {
                val line = rawLine.substringBefore('#').trim()
                if (line.isEmpty()) continue
                val secMatch = SECTION_HEADER_RE.matchEntire(line)
                if (secMatch != null) {
                    section = secMatch.groupValues[1].lowercase()
                    continue
                }
                val kv = KEY_VALUE_RE.matchEntire(line) ?: continue
                val key = kv.groupValues[1].trim()
                val rhs = kv.groupValues[2].trim()

                when (section) {
                    "versions" -> {
                        val ver = rhs.trim('"', '\'')
                        if (ver.isNotEmpty()) versionsMap[key] = ver
                    }
                    "libraries" -> {
                        val parsed = parseTomlLibraryEntry(key, rhs, versionsMap, filePath)
                        if (parsed != null) {
                            catalogByAlias[key] = parsed
                            catalogByAccessor[normalizeCatalogAccessor(key)] = parsed
                            // Every library declared in libs.versions.toml is immediately registered!
                            discovered[parsed.coordinateKey] = parsed
                        }
                    }
                    "bundles" -> {
                        val refs = BUNDLE_ARRAY_ITEM_RE.findAll(rhs).map { it.groupValues[1] }.toList()
                        bundlesByAccessor[normalizeCatalogAccessor(key)] = refs
                    }
                }
            }
        }

        // 2. Parse all build.gradle.kts / build.gradle files
        for ((filePath, content) in gradleAndTomlFiles) {
            if (!filePath.endsWith(".gradle.kts") && !filePath.endsWith(".gradle")) continue
            val sanitized = AutoImportEngine.stripCommentsAndStringsPreservingLines(content)
            val scriptVars = mutableMapOf<String, String>()
            for (vm in VAL_VERSION_RE.findAll(content)) {
                scriptVars[vm.groupValues[1]] = vm.groupValues[2]
            }

            // Direct string coordinates ("group:artifact:version" or "group:artifact:$ver")
            for (m in DIRECT_COORD_RE.findAll(content)) {
                val g = m.groupValues[1]
                val a = m.groupValues[2]
                val rawVer = m.groupValues[3].takeIf { it.isNotBlank() }
                val resolvedVer = interpolateGradleString(rawVer, scriptVars, versionsMap)
                val lib = DeclaredLibrary(
                    group = g,
                    artifact = a,
                    version = resolvedVer,
                    sourceFile = filePath
                )
                discovered[lib.coordinateKey] = lib
            }

            // Named group = "...", name = "..."
            for (m in NAMED_COORD_RE.findAll(content)) {
                val g = m.groupValues[1]
                val a = m.groupValues[2]
                val v = interpolateGradleString(m.groupValues[3].takeIf { it.isNotBlank() }, scriptVars, versionsMap)
                val lib = DeclaredLibrary(group = g, artifact = a, version = v, sourceFile = filePath)
                discovered[lib.coordinateKey] = lib
            }

            // Version catalog references: libs.bundles.xxx and libs.xxx.yyy
            for (m in LIBS_ACCESSOR_RE.findAll(sanitized)) {
                val accessor = m.groupValues[1]
                if (accessor.startsWith("plugins.") || accessor.startsWith("versions.")) continue
                if (accessor.startsWith("bundles.")) {
                    val bKey = normalizeCatalogAccessor(accessor.removePrefix("bundles."))
                    for (alias in bundlesByAccessor[bKey].orEmpty()) {
                        catalogByAlias[alias]?.let { discovered[it.coordinateKey] = it }
                    }
                } else {
                    val norm = normalizeCatalogAccessor(accessor)
                    catalogByAccessor[norm]?.let { discovered[it.coordinateKey] = it }
                }
            }

            // Compose Multiplatform DSL shorthands (compose.material3, compose.foundation, etc.)
            for ((dslKey, coordPair) in CMP_DSL_MAP) {
                if (sanitized.contains(dslKey)) {
                    val lib = DeclaredLibrary(
                        group = coordPair.first,
                        artifact = coordPair.second,
                        sourceFile = filePath
                    )
                    discovered.putIfAbsent(lib.coordinateKey, lib)
                }
            }
        }

        return discovered.values.toSet()
    }

    private fun parseTomlLibraryEntry(
        alias: String,
        rhs: String,
        versions: Map<String, String>,
        sourceFile: String
    ): DeclaredLibrary? {
        if (rhs.startsWith("\"") || rhs.startsWith("'")) {
            val clean = rhs.trim('"', '\'')
            val parts = clean.split(':')
            if (parts.size >= 2) {
                return DeclaredLibrary(
                    group = parts[0],
                    artifact = parts[1],
                    version = parts.getOrNull(2),
                    aliasName = alias,
                    sourceFile = sourceFile
                )
            }
            return null
        }

        if (rhs.startsWith("{")) {
            val fields = TOML_FIELD_RE.findAll(rhs).associate { it.groupValues[1] to it.groupValues[2] }
            val version = when {
                fields.containsKey("version.ref") -> versions[fields["version.ref"]]
                fields.containsKey("version") -> fields["version"]
                else -> null
            }
            val moduleVal = fields["module"]
            if (!moduleVal.isNullOrBlank() && moduleVal.contains(':')) {
                val parts = moduleVal.split(':')
                return DeclaredLibrary(
                    group = parts[0],
                    artifact = parts[1],
                    version = version ?: parts.getOrNull(2),
                    aliasName = alias,
                    sourceFile = sourceFile
                )
            }
            val group = fields["group"]
            val name = fields["name"]
            if (!group.isNullOrBlank() && !name.isNullOrBlank()) {
                return DeclaredLibrary(
                    group = group,
                    artifact = name,
                    version = version,
                    aliasName = alias,
                    sourceFile = sourceFile
                )
            }
        }
        return null
    }

    private fun normalizeCatalogAccessor(raw: String): String =
        raw.trim().replace('-', '.').replace('_', '.').lowercase()

    private fun interpolateGradleString(
        raw: String?,
        scriptVars: Map<String, String>,
        tomlVersions: Map<String, String>
    ): String? {
        if (raw == null) return null
        var out: String = raw
        val varMatch = Regex("""\$\{?([A-Za-z_][A-Za-z0-9_]*)}?""").findAll(raw).toList()
        for (m in varMatch) {
            val name = m.groupValues[1]
            val replacement = scriptVars[name] ?: tomlVersions[name]
            if (replacement != null) {
                out = out.replace(m.value, replacement)
            }
        }
        return out
    }
}

/**
 * Pure-Kotlin JVM .class / .jar / .aar (classes.jar) binary bytecode extractor.
 * Extracts public classes, interfaces, objects, enums, @Composable functions,
 * top-level/extension functions (unmangling Kotlin value-class -hash), and properties!
 */
object JarAarBytecodeIndexer {

    private val IDENT_RE = Regex("""^[A-Za-z_][A-Za-z0-9_]*$""")

    fun indexArchiveFile(file: File, originArtifact: String = file.name): List<SymbolEntry> {
        if (!file.isFile) return emptyList()
        return runCatching {
            if (file.name.endsWith(".aar", ignoreCase = true)) {
                ZipInputStream(file.inputStream().buffered()).use { aarZip ->
                    var entry = aarZip.nextEntry
                    while (entry != null) {
                        if (entry.name == "classes.jar") {
                            val jarBytes = aarZip.readBytes()
                            return@runCatching indexJarBytes(jarBytes, originArtifact)
                        }
                        entry = aarZip.nextEntry
                    }
                    emptyList()
                }
            } else if (file.name.endsWith(".jar", ignoreCase = true)) {
                indexJarBytes(file.readBytes(), originArtifact)
            } else {
                emptyList()
            }
        }.getOrDefault(emptyList())
    }

    fun indexJarBytes(jarBytes: ByteArray, originArtifact: String = ""): List<SymbolEntry> {
        val collected = LinkedHashMap<String, SymbolEntry>()
        runCatching {
            ZipInputStream(ByteArrayInputStream(jarBytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory &&
                        entry.name.endsWith(".class") &&
                        !entry.name.startsWith("META-INF/")
                    ) {
                        val classBytes = zis.readBytes()
                        for (sym in parseClassBytes(classBytes, originArtifact)) {
                            collected.putIfAbsent("${sym.fqcn}#${sym.kind}", sym)
                        }
                    }
                    entry = zis.nextEntry
                }
            }
        }
        return collected.values.toList()
    }

    fun parseClassBytes(raw: ByteArray, originArtifact: String = ""): List<SymbolEntry> {
        if (raw.size < 24) return emptyList()
        val dis = DataInputStream(ByteArrayInputStream(raw))
        return runCatching {
            val magic = dis.readInt()
            if (magic != 0xCAFEBABE.toInt()) return emptyList()
            dis.readUnsignedShort() // minor
            dis.readUnsignedShort() // major
            val cpCount = dis.readUnsignedShort()
            val utf8Pool = arrayOfNulls<String>(cpCount)
            val classNameIdx = IntArray(cpCount)

            var i = 1
            while (i < cpCount) {
                when (val tag = dis.readUnsignedByte()) {
                    1 -> utf8Pool[i] = dis.readUTF()
                    7 -> classNameIdx[i] = dis.readUnsignedShort()
                    8, 16, 19, 20 -> dis.skipBytes(2)
                    3, 4, 9, 10, 11, 12, 17, 18 -> dis.skipBytes(4)
                    5, 6 -> {
                        dis.skipBytes(8)
                        i++
                    }
                    15 -> dis.skipBytes(3)
                    else -> return emptyList()
                }
                i++
            }

            val accessFlags = dis.readUnsignedShort()
            val thisClass = dis.readUnsignedShort()
            dis.readUnsignedShort() // superClass
            val interfacesCount = dis.readUnsignedShort()

            // Public & non-synthetic only
            if ((accessFlags and 0x0001) == 0 || (accessFlags and 0x1000) != 0) return emptyList()

            val internalName = utf8Pool.getOrNull(classNameIdx.getOrElse(thisClass) { 0 }).orEmpty()
            if (!internalName.contains('/')) return emptyList()
            val segments = internalName.split('/')
            if (segments.dropLast(1).any { it == "internal" }) return emptyList()

            val clsPart = segments.last()
            if (clsPart == "R" ||
                clsPart == "BuildConfig" ||
                clsPart.startsWith("R$") ||
                clsPart.startsWith("ComposableSingletons$") ||
                clsPart.contains("$$") ||
                clsPart.split('$').any { it.isNotEmpty() && it[0].isDigit() }
            ) {
                return emptyList()
            }

            val pkg = segments.dropLast(1).joinToString(".")
            dis.skipBytes(interfacesCount * 2)

            val fieldsCount = dis.readUnsignedShort()
            var hasSingletonInstance = false
            repeat(fieldsCount) {
                val fAccess = dis.readUnsignedShort()
                val fNameIdx = dis.readUnsignedShort()
                dis.readUnsignedShort() // fDescIdx
                val attrCount = dis.readUnsignedShort()
                if (utf8Pool.getOrNull(fNameIdx) == "INSTANCE" && (fAccess and 0x0019) == 0x0019) {
                    hasSingletonInstance = true
                }
                repeat(attrCount) {
                    dis.readUnsignedShort()
                    val attrLen = dis.readInt()
                    if (attrLen > 0) dis.skipBytes(attrLen)
                }
            }

            val methodsCount = dis.readUnsignedShort()
            var hasPublicConstructor = false
            val staticMethods = mutableListOf<Pair<String, String>>()
            repeat(methodsCount) {
                val mAccess = dis.readUnsignedShort()
                val mNameIdx = dis.readUnsignedShort()
                val mDescIdx = dis.readUnsignedShort()
                val attrCount = dis.readUnsignedShort()
                repeat(attrCount) {
                    dis.readUnsignedShort()
                    val attrLen = dis.readInt()
                    if (attrLen > 0) dis.skipBytes(attrLen)
                }
                val mName = utf8Pool.getOrNull(mNameIdx).orEmpty()
                val mDesc = utf8Pool.getOrNull(mDescIdx).orEmpty()
                if (mName == "<init>" && (mAccess and 0x0001) != 0) {
                    hasPublicConstructor = true
                } else if ((mAccess and 0x0009) == 0x0009 &&
                    (mAccess and 0x1040) == 0 &&
                    !mName.contains('$') &&
                    !mName.startsWith('<')
                ) {
                    staticMethods.add(mName to mDesc)
                }
            }

            val cpSet = utf8Pool.filterNotNull().toHashSet()
            val origin = classifyOrigin(pkg)
            val out = mutableListOf<SymbolEntry>()

            val isPureKtFacade = !clsPart.contains('$') &&
                clsPart.endsWith("Kt") &&
                !hasPublicConstructor &&
                !hasSingletonInstance

            if (!isPureKtFacade && !clsPart.contains('$') && IDENT_RE.matches(clsPart)) {
                val kind = when {
                    (accessFlags and 0x4000) != 0 -> SymbolKind.ENUM
                    (accessFlags and 0x0200) != 0 -> SymbolKind.INTERFACE
                    hasSingletonInstance -> SymbolKind.OBJECT
                    else -> SymbolKind.CLASS
                }
                out.add(SymbolEntry(clsPart, pkg, kind, origin, originArtifact))
            }

            val canHoldTopLevelCallables = !clsPart.contains('$') &&
                staticMethods.isNotEmpty() &&
                (clsPart.endsWith("Kt") || (!hasPublicConstructor && !hasSingletonInstance && (accessFlags and 0x0600) == 0))

            if (canHoldTopLevelCallables) {
                for ((mName, mDesc) in staticMethods) {
                    val clean = mName.substringBefore('-')
                    if (!IDENT_RE.matches(clean)) continue
                    when {
                        mDesc.contains("Landroidx/compose/runtime/Composer;") -> {
                            out.add(SymbolEntry(clean, pkg, SymbolKind.COMPOSABLE, origin, originArtifact))
                        }
                        clean.length > 3 && clean.startsWith("get") && clean[3].isUpperCase() && !mDesc.endsWith(")V") -> {
                            val rest = clean.substring(3)
                            val decap = rest.replaceFirstChar { it.lowercase() }
                            when {
                                cpSet.contains(decap) ->
                                    out.add(SymbolEntry(decap, pkg, SymbolKind.PROPERTY, origin, originArtifact))
                                cpSet.contains(rest) ->
                                    out.add(SymbolEntry(rest, pkg, SymbolKind.PROPERTY, origin, originArtifact))
                                else ->
                                    out.add(SymbolEntry(clean, pkg, SymbolKind.FUNCTION, origin, originArtifact))
                            }
                        }
                        !(clean.length > 3 && clean.startsWith("set") && clean[3].isUpperCase() && mDesc.endsWith(")V")) -> {
                            out.add(SymbolEntry(clean, pkg, SymbolKind.FUNCTION, origin, originArtifact))
                        }
                    }
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    internal fun classifyOrigin(packageName: String): SymbolOrigin = when {
        packageName.startsWith("androidx.compose.") -> SymbolOrigin.JETPACK_COMPOSE
        packageName.startsWith("org.jetbrains.compose.") -> SymbolOrigin.COMPOSE_MULTIPLATFORM
        packageName.startsWith("kotlin.") || packageName.startsWith("kotlinx.") -> SymbolOrigin.KOTLIN_STDLIB
        packageName.startsWith("android.") -> SymbolOrigin.ANDROID_SDK
        else -> SymbolOrigin.EXTERNAL_LIBRARY
    }
}

/**
 * Loads the pre-indexed compressed Gradle library bytecode catalog (assets/gradle_catalog_index.json.gz)
 * and resolves the transitive dependency closure strictly for libraries declared in
 * the active project's libs.versions.toml and build.gradle.kts!
 */
class AssetLibrarySymbolCatalog(private val context: Context) : LibrarySymbolCatalog {

    private data class CatalogData(
        val edges: Map<String, List<String>>,
        val artifacts: Map<String, List<SymbolEntry>>
    )

    @Volatile
    private var cachedCatalog: CatalogData? = null

    override fun resolveSymbolsForLibraries(libraries: Set<DeclaredLibrary>): List<SymbolEntry> {
        if (libraries.isEmpty()) return emptyList()
        val data = ensureLoaded() ?: return emptyList()

        // BFS transitive dependency closure across .pom / .module edges + KMP -android/-jvm variants
        val visited = LinkedHashSet<String>()
        val queue = ArrayDeque<String>()

        fun enqueueWithVariants(coord: String) {
            val candidates = listOf(
                coord,
                "$coord-android",
                "$coord-jvm"
            )
            for (c in candidates) {
                if ((data.artifacts.containsKey(c) || data.edges.containsKey(c)) && visited.add(c)) {
                    queue.addLast(c)
                }
            }
        }

        for (lib in libraries) {
            enqueueWithVariants(lib.coordinateKey)
            // If project declares compose-bom or any androidx.compose.* module without listing every sub-artifact,
            // include standard Compose UI/Foundation/Runtime/Animation/Material3 modules when BOM or plugin is used
            if (lib.coordinateKey == "androidx.compose:compose-bom") {
                listOf(
                    "androidx.compose.runtime:runtime",
                    "androidx.compose.runtime:runtime-saveable",
                    "androidx.compose.ui:ui",
                    "androidx.compose.ui:ui-unit",
                    "androidx.compose.ui:ui-graphics",
                    "androidx.compose.ui:ui-text",
                    "androidx.compose.foundation:foundation",
                    "androidx.compose.foundation:foundation-layout",
                    "androidx.compose.animation:animation",
                    "androidx.compose.material3:material3"
                ).forEach { enqueueWithVariants(it) }
            }
        }

        while (queue.isNotEmpty()) {
            val curr = queue.removeFirst()
            for (next in data.edges[curr].orEmpty()) {
                enqueueWithVariants(next)
            }
        }

        val resolved = LinkedHashMap<String, SymbolEntry>()
        for (coord in visited) {
            for (sym in data.artifacts[coord].orEmpty()) {
                resolved.putIfAbsent(sym.fqcn, sym)
            }
        }
        return resolved.values.toList()
    }

    private fun ensureLoaded(): CatalogData? {
        cachedCatalog?.let { return it }
        return synchronized(this) {
            cachedCatalog?.let { return it }
            runCatching {
                val jsonText = context.assets.open(ASSET_FILE_NAME).use { rawStream ->
                    GZIPInputStream(rawStream).bufferedReader(Charsets.UTF_8).use { it.readText() }
                }
                val root = JSONObject(jsonText)
                val edgesObj = root.optJSONObject("edges") ?: JSONObject()
                val edgesMap = HashMap<String, List<String>>(edgesObj.length())
                val edgeKeys = edgesObj.keys()
                while (edgeKeys.hasNext()) {
                    val k = edgeKeys.next()
                    val arr = edgesObj.optJSONArray(k) ?: continue
                    val list = ArrayList<String>(arr.length())
                    for (idx in 0 until arr.length()) {
                        list.add(arr.getString(idx))
                    }
                    edgesMap[k] = list
                }

                val artsObj = root.optJSONObject("artifacts") ?: JSONObject()
                val artsMap = HashMap<String, List<SymbolEntry>>(artsObj.length())
                val artKeys = artsObj.keys()
                while (artKeys.hasNext()) {
                    val coord = artKeys.next()
                    val artEntry = artsObj.optJSONObject(coord) ?: continue
                    val pkgsObj = artEntry.optJSONObject("packages") ?: continue
                    val list = ArrayList<SymbolEntry>()
                    val pkgKeys = pkgsObj.keys()
                    while (pkgKeys.hasNext()) {
                        val pkg = pkgKeys.next()
                        val origin = JarAarBytecodeIndexer.classifyOrigin(pkg)
                        val itemsArr = pkgsObj.optJSONArray(pkg) ?: continue
                        for (idx in 0 until itemsArr.length()) {
                            val pair = itemsArr.getJSONArray(idx)
                            val name = pair.getString(0)
                            val kind = when (pair.getString(1)) {
                                "I" -> SymbolKind.INTERFACE
                                "O" -> SymbolKind.OBJECT
                                "E" -> SymbolKind.ENUM
                                "M" -> SymbolKind.COMPOSABLE
                                "F" -> SymbolKind.FUNCTION
                                "P" -> SymbolKind.PROPERTY
                                else -> SymbolKind.CLASS
                            }
                            list.add(SymbolEntry(name, pkg, kind, origin, coord))
                        }
                    }
                    artsMap[coord] = list
                }

                CatalogData(edgesMap, artsMap).also { cachedCatalog = it }
            }.getOrNull()
        }
    }

    companion object {
        const val ASSET_FILE_NAME = "gradle_catalog_index.pack"
    }
}
