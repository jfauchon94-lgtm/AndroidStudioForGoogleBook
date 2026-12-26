package com.droid.smallstudio.data

import android.content.Context
import com.droid.smallstudio.domain.autoimport.JarAarBytecodeIndexer
import com.droid.smallstudio.domain.autoimport.KmpTargetSourceSet
import com.droid.smallstudio.domain.autoimport.SymbolEntry
import com.droid.smallstudio.domain.autoimport.SymbolKind
import java.io.File
import java.net.URL
import java.net.URLEncoder
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class CatalogLibraryPreset(
    val title: String,
    val group: String,
    val artifact: String,
    val version: String,
    val summary: String,
    val isMultiplatformReady: Boolean,
    val recommendedTarget: KmpTargetSourceSet
) {
    val coordinate: String get() = "$group:$artifact:$version"
}

data class DownloadedLibraryResult(
    val group: String,
    val artifact: String,
    val version: String,
    val archiveFile: File,
    val extractedSymbols: List<SymbolEntry>
)

data class MavenSearchArtifact(
    val group: String,
    val artifact: String,
    val latestVersion: String,
    val repositoryOrigin: String,
    val isMultiplatformReady: Boolean,
    val recommendedTarget: KmpTargetSourceSet,
    val description: String = "",
    val latestPreviewVersion: String? = null,
    val supportedTargets: List<String> = emptyList()
) {
    val coordinate: String get() = "$group:$artifact:$latestVersion"
}

data class DependencyUpdate(
    val group: String,
    val artifact: String,
    val currentVersion: String,
    val latestStable: String?,
    val latestPreview: String?
) {
    val coordinateKey: String get() = "$group:$artifact"
}

interface MavenRepositorySearchProvider {
    suspend fun searchRepositories(query: String): List<MavenSearchArtifact>

    /** Retourne (dernière stable, dernière préversion plus récente) ou null si le dépôt est injoignable. */
    suspend fun latestVersions(group: String, artifact: String): Pair<String?, String?>? = null
}

class DefaultHttpsMavenRepositorySearchProvider : MavenRepositorySearchProvider {

    override suspend fun searchRepositories(query: String): List<MavenSearchArtifact> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isBlank()) {
                return@withContext MavenLibraryManager.defaultPresetsAsSearchArtifacts()
            }

            val merged = LinkedHashMap<String, MavenSearchArtifact>()

            coroutineScope {
                val googleGroups = selectGoogleMavenGroups(trimmed)
                val googleDeferreds = googleGroups.map { grp ->
                    async {
                        val groupPath = grp.replace('.', '/')
                        val xml = fetchHttpsText(
                            "$GOOGLE_MAVEN_BASE/$groupPath/group-index.xml",
                            timeoutMs = 5_000
                        )
                        if (xml != null) {
                            parseGoogleMavenGroupIndexXml(grp, xml, trimmed)
                        } else {
                            emptyList()
                        }
                    }
                }

                val centralDeferred = async {
                    val solrQuery = buildMavenCentralQuery(trimmed)
                    val encoded = URLEncoder.encode(solrQuery, "UTF-8")
                    val path = "select?q=$encoded&rows=40&wt=json"
                    // central.sonatype.com répond rapidement ; search.maven.org sert de secours.
                    val json = fetchHttpsText("https://central.sonatype.com/solrsearch/$path", timeoutMs = 7_000)
                        ?: fetchHttpsText("https://search.maven.org/solrsearch/$path", timeoutMs = 7_000)
                    val parsed = if (json != null) parseMavenCentralSolrJson(json) else emptyList()
                    // Version exacte (stable + préversion) lue dans maven-metadata.xml de repo1
                    parsed.take(15).map { item ->
                        async { enrichFromMavenMetadata(item) }
                    }.awaitAll() + parsed.drop(15)
                }

                val googleLists = googleDeferreds.awaitAll()
                val centralList = centralDeferred.await()

                for (list in googleLists) {
                    for (item in list.take(25)) {
                        merged.putIfAbsent("${item.group}:${item.artifact}", item)
                    }
                }
                for (item in centralList) {
                    merged.putIfAbsent("${item.group}:${item.artifact}", item)
                }
            }

            if (merged.isEmpty()) {
                val lowerTokens = trimmed.lowercase().split(Regex("[\\s:]+")).filter { it.isNotBlank() }
                return@withContext MavenLibraryManager.defaultPresetsAsSearchArtifacts(
                    originLabel = "Catalogue local (hors-ligne)"
                ).filter { item ->
                    val haystack = "${item.group}:${item.artifact} ${item.description}".lowercase()
                    lowerTokens.all { haystack.contains(it) }
                }
            }

            val qLower = trimmed.lowercase()
            merged.values.sortedWith(
                compareByDescending<MavenSearchArtifact> { it.artifact.lowercase() == qLower }
                    .thenByDescending { it.artifact.lowercase().startsWith(qLower) }
                    .thenByDescending {
                        it.group.startsWith("androidx.compose") ||
                            it.group.startsWith("org.jetbrains.compose") ||
                            it.isMultiplatformReady
                    }
                    .thenBy { it.group }
                    .thenBy { it.artifact }
            ).take(70)
        }

    override suspend fun latestVersions(group: String, artifact: String): Pair<String?, String?>? =
        withContext(Dispatchers.IO) {
            val googleFirst = group.startsWith("androidx.") ||
                group.startsWith("com.google.") ||
                group.startsWith("com.android.")
            suspend fun fromGoogle(): List<String>? {
                val xml = fetchHttpsText(
                    "$GOOGLE_MAVEN_BASE/${group.replace('.', '/')}/group-index.xml",
                    timeoutMs = 5_000
                ) ?: return null
                val m = Regex("""<${Regex.escape(artifact)}\s+versions="([^"]+)"""").find(xml) ?: return null
                return m.groupValues[1].split(',').map { it.trim() }.filter { it.isNotEmpty() }
            }
            fun fromCentral(): List<String>? {
                val xml = fetchHttpsText(
                    "https://repo1.maven.org/maven2/${group.replace('.', '/')}/$artifact/maven-metadata.xml",
                    timeoutMs = 5_000
                ) ?: return null
                return METADATA_VERSION_RE.findAll(xml).map { it.groupValues[1].trim() }.toList()
            }
            val versions = if (googleFirst) (fromGoogle() ?: fromCentral()) else (fromCentral() ?: fromGoogle())
            versions?.takeIf { it.isNotEmpty() }?.let { pickStableAndPreview(it) }
        }

    private fun enrichFromMavenMetadata(item: MavenSearchArtifact): MavenSearchArtifact {
        val url = "https://repo1.maven.org/maven2/${item.group.replace('.', '/')}/${item.artifact}/maven-metadata.xml"
        val xml = fetchHttpsText(url, timeoutMs = 4_000) ?: return item
        val versions = METADATA_VERSION_RE.findAll(xml).map { it.groupValues[1].trim() }.toList()
        if (versions.isEmpty()) return item
        val (stable, preview) = pickStableAndPreview(versions)
        val chosen = stable ?: preview ?: item.latestVersion
        var enriched = item.copy(
            latestVersion = chosen,
            latestPreviewVersion = if (stable != null) preview else null
        )
        if (item.isMultiplatformReady) {
            val moduleUrl = "https://repo1.maven.org/maven2/${item.group.replace('.', '/')}/${item.artifact}/$chosen/${item.artifact}-$chosen.module"
            val moduleJson = fetchHttpsText(moduleUrl, timeoutMs = 4_000)
            val platforms = if (moduleJson != null) parseModulePlatforms(moduleJson) else emptySet()
            if (platforms.isNotEmpty()) {
                enriched = enriched.copy(
                    recommendedTarget = targetFromPlatforms(platforms),
                    supportedTargets = platforms.sorted()
                )
            }
        }
        return enriched
    }

    private fun fetchHttpsText(httpsUrl: String, timeoutMs: Int): String? {
        require(httpsUrl.startsWith("https://")) { "Seul HTTPS est autorisé." }
        return runCatching {
            val conn = (URL(httpsUrl).openConnection() as HttpsURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/json, application/xml, text/xml")
                setRequestProperty("User-Agent", "SmallAndroidStudio/1.4.0")
            }
            try {
                if (conn.responseCode !in 200..299) return null
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private fun selectGoogleMavenGroups(query: String): List<String> {
        val lower = query.lowercase()
        val explicitGroup = query.substringBefore(':').trim().takeIf {
            it.contains('.') && !it.contains(' ')
        }
        val candidates = LinkedHashSet<String>()
        if (explicitGroup != null) {
            candidates.add(explicitGroup)
        }
        val tokens = lower.split(Regex("[\\s:._-]+")).filter { it.length >= 2 }
        for (grp in KNOWN_GOOGLE_COMPOSE_GROUPS) {
            if (tokens.any { tok -> grp.contains(tok) }) {
                candidates.add(grp)
            }
            if (candidates.size >= 10) break
        }
        if (candidates.isEmpty()) {
            candidates.addAll(
                listOf(
                    "androidx.compose.material3",
                    "androidx.compose.foundation",
                    "androidx.compose.ui",
                    "androidx.navigation"
                )
            )
        }
        return candidates.take(10)
    }

    private fun buildMavenCentralQuery(query: String): String {
        if (query.contains(':') && !query.contains(' ')) {
            val parts = query.split(':', limit = 2)
            val g = parts[0].trim()
            val a = parts[1].trim()
            if (g.isNotEmpty() && a.isNotEmpty()) {
                return "g:$g AND a:$a*"
            }
        }
        return query
    }

    companion object {
        private const val GOOGLE_MAVEN_BASE = "https://dl.google.com/dl/android/maven2"
        private val METADATA_VERSION_RE = Regex("""<version>([^<]+)</version>""")
        private val PRERELEASE_RE = Regex("(?i)(alpha|beta|rc|dev|eap|snapshot|-m\\d)")

        /** Lit un fichier Gradle `.module` et retourne les familles de cibles : android, desktop, ios, native, js, wasm. */
        fun parseModulePlatforms(moduleJson: String): Set<String> {
            return runCatching {
                val out = sortedSetOf<String>()
                val variants = JSONObject(moduleJson).optJSONArray("variants") ?: return emptySet()
                for (i in 0 until variants.length()) {
                    val attrs = variants.getJSONObject(i).optJSONObject("attributes") ?: continue
                    when (attrs.optString("org.jetbrains.kotlin.platform.type")) {
                        "androidJvm" -> out.add("android")
                        "jvm" -> out.add("desktop")
                        "js" -> out.add("js")
                        "wasm" -> out.add("wasm")
                        "native" -> {
                            val nt = attrs.optString("org.jetbrains.kotlin.native.target").lowercase()
                            out.add(if (nt.startsWith("ios") || nt.startsWith("macos") || nt.startsWith("tvos") || nt.startsWith("watchos")) "ios" else "native")
                        }
                    }
                }
                out
            }.getOrDefault(emptySet())
        }

        fun targetFromPlatforms(platforms: Set<String>): KmpTargetSourceSet {
            val families = platforms.map { if (it == "native") "ios" else if (it == "js") "wasm" else it }.toSet()
            return when {
                families.size >= 2 -> KmpTargetSourceSet.COMMON_MAIN
                families == setOf("ios") -> KmpTargetSourceSet.IOS_MAIN
                families == setOf("wasm") -> KmpTargetSourceSet.WASM_JS_MAIN
                families == setOf("desktop") -> KmpTargetSourceSet.DESKTOP_MAIN
                families == setOf("android") -> KmpTargetSourceSet.ANDROID_MAIN
                else -> KmpTargetSourceSet.COMMON_MAIN
            }
        }

        fun isPreRelease(v: String): Boolean = PRERELEASE_RE.containsMatchIn(v)

        private fun qualifierRank(q: String): Int {
            val l = q.lowercase()
            return when {
                q.isEmpty() -> 5
                l.startsWith("rc") -> 4
                l.startsWith("beta") -> 3
                l.startsWith("alpha") -> 2
                else -> 1
            }
        }

        fun compareVersions(a: String, b: String): Int {
            fun split(v: String): Triple<List<Int>, Int, Int> {
                val base = v.substringBefore('-')
                val qual = v.substringAfter('-', "")
                val nums = base.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
                val qn = qual.filter(Char::isDigit).toIntOrNull() ?: 0
                return Triple(nums, qualifierRank(qual), qn)
            }
            val (na, ra, qa) = split(a)
            val (nb, rb, qb) = split(b)
            for (i in 0 until maxOf(na.size, nb.size)) {
                val c = (na.getOrElse(i) { 0 }).compareTo(nb.getOrElse(i) { 0 })
                if (c != 0) return c
            }
            if (ra != rb) return ra.compareTo(rb)
            return qa.compareTo(qb)
        }

        /** Retourne (dernière stable, dernière préversion plus récente que la stable ou null). */
        fun pickStableAndPreview(versions: List<String>): Pair<String?, String?> {
            val stable = versions.filterNot { isPreRelease(it) }.maxWithOrNull { x, y -> compareVersions(x, y) }
            val newest = versions.maxWithOrNull { x, y -> compareVersions(x, y) }
            val preview = if (newest != null && newest != stable && (stable == null || compareVersions(newest, stable) > 0)) newest else null
            return stable to preview
        }

        private val GOOGLE_ARTIFACT_TAG_RE =
            Regex("""<([A-Za-z0-9._-]+)\s+versions="([^"]+)"\s*/>""")

        private val KMP_NATIVE_TARGET_SUFFIXES = listOf(
            "-iosarm64",
            "-iossimulatorarm64",
            "-iosx64",
            "-macosarm64",
            "-macosx64",
            "-linuxx64",
            "-linuxarm64",
            "-mingwx64",
            "-tvosarm64",
            "-watchosarm64",
            "-metadata"
        )

        private val KNOWN_GOOGLE_COMPOSE_GROUPS = listOf(
            "androidx.compose.material3",
            "androidx.compose.material3.adaptive",
            "androidx.compose.foundation",
            "androidx.compose.ui",
            "androidx.compose.animation",
            "androidx.compose.runtime",
            "androidx.compose.material",
            "androidx.navigation",
            "androidx.lifecycle",
            "androidx.activity",
            "androidx.window",
            "androidx.glance",
            "androidx.paging",
            "androidx.room",
            "androidx.datastore",
            "androidx.constraintlayout"
        )

        fun inferMultiplatformAndTarget(
            group: String,
            artifact: String
        ): Pair<Boolean, KmpTargetSourceSet> {
            val g = group.lowercase()
            val a = artifact.lowercase()
            return when {
                a.endsWith("-darwin") || a.contains("-ios") || a.endsWith("-apple") ->
                    true to KmpTargetSourceSet.IOS_MAIN
                a.endsWith("-swing") || a.contains("-desktop") || g.contains(".desktop") ->
                    true to KmpTargetSourceSet.DESKTOP_MAIN
                a.contains("-wasm") || a.endsWith("-js") || a.contains("-browser") ->
                    true to KmpTargetSourceSet.WASM_JS_MAIN
                a.contains("-test") || a.endsWith("-testing") -> {
                    val kmp = g.startsWith("org.jetbrains.") || g.startsWith("io.ktor")
                    kmp to KmpTargetSourceSet.COMMON_TEST
                }
                a.endsWith("-okhttp") ->
                    true to KmpTargetSourceSet.ANDROID_MAIN
                g.startsWith("org.jetbrains.compose") ||
                    g.startsWith("org.jetbrains.androidx") ||
                    g.startsWith("org.jetbrains.kotlinx") ||
                    g.startsWith("io.ktor") ||
                    g.startsWith("io.coil-kt.coil3") ||
                    g.startsWith("cafe.adriel.voyager") ||
                    g.startsWith("com.arkivanov") ||
                    g.startsWith("app.cash.sqldelight") ||
                    g.startsWith("io.insert-koin") ||
                    g.startsWith("androidx.room") ||
                    g.startsWith("androidx.datastore") ||
                    g.startsWith("androidx.sqlite") ||
                    g.startsWith("androidx.collection") ->
                    true to KmpTargetSourceSet.COMMON_MAIN
                else ->
                    false to KmpTargetSourceSet.ANDROID_APP
            }
        }

        private fun normalizeKmpArtifactName(rawArtifact: String): String {
            val lower = rawArtifact.lowercase()
            for (suffix in KMP_NATIVE_TARGET_SUFFIXES) {
                if (lower.endsWith(suffix) && rawArtifact.length > suffix.length) {
                    return rawArtifact.dropLast(suffix.length)
                }
            }
            return rawArtifact
        }

        fun parseGoogleMavenGroupIndexXml(
            group: String,
            xmlText: String,
            query: String
        ): List<MavenSearchArtifact> {
            val tokens = query.trim().lowercase()
                .split(Regex("[\\s:]+"))
                .filter { it.isNotBlank() }
            val byArtifact = LinkedHashMap<String, MavenSearchArtifact>()

            for (match in GOOGLE_ARTIFACT_TAG_RE.findAll(xmlText)) {
                val rawArtifact = match.groupValues[1].trim()
                val versionsCsv = match.groupValues[2]
                if (rawArtifact.endsWith("-android") ||
                    rawArtifact.endsWith("-jvm") ||
                    rawArtifact.endsWith("-desktop") ||
                    rawArtifact.contains("stubs") ||
                    KMP_NATIVE_TARGET_SUFFIXES.any { rawArtifact.lowercase().endsWith(it) }
                ) {
                    continue
                }
                val haystack = "$group:$rawArtifact".lowercase()
                if (tokens.isNotEmpty() && !tokens.all { haystack.contains(it) }) {
                    continue
                }
                val versions = versionsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (versions.isEmpty()) continue
                val (stableV, previewV) = pickStableAndPreview(versions)
                val preferredVersion = stableV ?: previewV ?: versions.last()

                val (isKmp, target) = inferMultiplatformAndTarget(group, rawArtifact)
                byArtifact[rawArtifact] = MavenSearchArtifact(
                    group = group,
                    artifact = rawArtifact,
                    latestVersion = preferredVersion,
                    repositoryOrigin = "Google Maven",
                    isMultiplatformReady = isKmp,
                    recommendedTarget = target,
                    description = if (isKmp) "Google Maven · Multiplateforme KMP" else "Google Maven · Jetpack Compose / AndroidX",
                    latestPreviewVersion = if (stableV != null) previewV else null
                )
            }
            return byArtifact.values.toList()
        }

        fun parseMavenCentralSolrJson(jsonText: String): List<MavenSearchArtifact> {
            return runCatching {
                val root = JSONObject(jsonText)
                val response = root.optJSONObject("response") ?: return emptyList()
                val docs = response.optJSONArray("docs") ?: return emptyList()
                val deduplicated = LinkedHashMap<String, MavenSearchArtifact>()

                for (i in 0 until docs.length()) {
                    val doc = docs.getJSONObject(i)
                    val group = doc.optString("g").trim()
                    val rawArtifact = doc.optString("a").trim()
                    val version = doc.optString("latestVersion")
                        .ifBlank { doc.optString("v") }
                        .trim()
                    if (group.isEmpty() || rawArtifact.isEmpty() || version.isEmpty()) continue

                    val artifact = normalizeKmpArtifactName(rawArtifact)
                    val key = "$group:$artifact"
                    if (deduplicated.containsKey(key)) continue

                    val ec = doc.optJSONArray("ec")
                    var hasKmpMetadata = false
                    if (ec != null) {
                        for (j in 0 until ec.length()) {
                            if (ec.optString(j) == "-kotlin-tooling-metadata.json") hasKmpMetadata = true
                        }
                    }
                    val (heuristicKmp, heuristicTarget) = inferMultiplatformAndTarget(group, artifact)
                    val isKmp = hasKmpMetadata || heuristicKmp
                    val target = if (hasKmpMetadata && heuristicTarget == KmpTargetSourceSet.ANDROID_APP) {
                        KmpTargetSourceSet.COMMON_MAIN
                    } else heuristicTarget
                    deduplicated[key] = MavenSearchArtifact(
                        group = group,
                        artifact = artifact,
                        latestVersion = version,
                        repositoryOrigin = "Maven Central",
                        isMultiplatformReady = isKmp,
                        recommendedTarget = target,
                        description = if (isKmp) "Maven Central · Compose Multiplatform / KMP" else "Maven Central · Android / JVM"
                    )
                }
                deduplicated.values.toList()
            }.getOrDefault(emptyList())
        }
    }
}

interface MavenArtifactFetcher {
    suspend fun fetchArtifactArchive(
        group: String,
        artifact: String,
        version: String,
        destDir: File
    ): File
}

/**
 * Downloads real .aar or .jar Maven artifacts over strict HTTPS (TLS 1.2+) from
 * Google Maven (https://dl.google.com/dl/android/maven2) and Maven Central (https://repo1.maven.org/maven2).
 * Automatically resolves Kotlin Multiplatform -android / -jvm / -desktop artifact variants when the root
 * coordinate is a KMP metadata stub. Never loads or executes downloaded bytecode (Play Protect compliant).
 */
class DefaultHttpsMavenArtifactFetcher : MavenArtifactFetcher {

    override suspend fun fetchArtifactArchive(
        group: String,
        artifact: String,
        version: String,
        destDir: File
    ): File = withContext(Dispatchers.IO) {
        destDir.mkdirs()
        val preferGoogleFirst = group.startsWith("androidx.") ||
            group.startsWith("com.google.") ||
            group.startsWith("com.android.")

        val repositories = if (preferGoogleFirst) {
            listOf(GOOGLE_MAVEN_HTTPS, MAVEN_CENTRAL_HTTPS)
        } else {
            listOf(MAVEN_CENTRAL_HTTPS, GOOGLE_MAVEN_HTTPS)
        }

        val groupPath = group.replace('.', '/')
        val candidateArtifacts = listOf(
            "$artifact-android",
            "$artifact-jvm",
            "$artifact-desktop",
            artifact
        )
        val extensions = listOf("aar", "jar")

        var fallbackDownloaded: File? = null

        for (candArt in candidateArtifacts) {
            for (repo in repositories) {
                for (ext in extensions) {
                    val remoteUrl = "$repo/$groupPath/$candArt/$version/$candArt-$version.$ext"
                    val tempDest = File(destDir, "$candArt-$version.$ext")
                    if (tryDownloadHttps(remoteUrl, tempDest)) {
                        if (archiveHasClassBytecode(tempDest)) {
                            return@withContext tempDest
                        } else if (fallbackDownloaded == null) {
                            fallbackDownloaded = tempDest
                        }
                    }
                }
            }
        }

        fallbackDownloaded
            ?: throw IllegalStateException(
                "Introuvable sur Google Maven / Maven Central (HTTPS) : $group:$artifact:$version"
            )
    }

    private fun tryDownloadHttps(httpsUrl: String, destFile: File): Boolean {
        require(httpsUrl.startsWith("https://")) { "Seul HTTPS est autorisé." }
        return runCatching {
            val conn = (URL(httpsUrl).openConnection() as HttpsURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 30_000
                instanceFollowRedirects = true
            }
            try {
                if (conn.responseCode != 200) return false
                val tmp = File(destFile.parentFile, ".${destFile.name}.part")
                conn.inputStream.use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                }
                if (tmp.length() <= 0L) {
                    tmp.delete()
                    return false
                }
                if (destFile.exists()) destFile.delete()
                tmp.renameTo(destFile)
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)
    }

    private fun archiveHasClassBytecode(file: File): Boolean {
        return runCatching {
            ZipInputStream(file.inputStream().buffered()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (entry.name == "classes.jar" || entry.name.endsWith(".class")) {
                        return@runCatching true
                    }
                    entry = zis.nextEntry
                }
                false
            }
        }.getOrDefault(false)
    }

    companion object {
        private const val GOOGLE_MAVEN_HTTPS = "https://dl.google.com/dl/android/maven2"
        private const val MAVEN_CENTRAL_HTTPS = "https://repo1.maven.org/maven2"
    }
}

class MavenLibraryManager(
    private val context: Context,
    private val fetcher: MavenArtifactFetcher = DefaultHttpsMavenArtifactFetcher(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val searchProvider: MavenRepositorySearchProvider = DefaultHttpsMavenRepositorySearchProvider()
) {
    private val mavenCacheRoot: File
        get() = File(context.filesDir, "maven_cache").apply { mkdirs() }

    fun presetCatalog(): List<CatalogLibraryPreset> = PRESET_LIBRARIES

    suspend fun latestVersions(group: String, artifact: String): Pair<String?, String?>? =
        withContext(ioDispatcher) { searchProvider.latestVersions(group, artifact) }

    suspend fun searchMavenRepositories(query: String): List<MavenSearchArtifact> =
        withContext(ioDispatcher) {
            searchProvider.searchRepositories(query)
        }

    suspend fun downloadAndIndexLibrary(
        group: String,
        artifact: String,
        version: String
    ): DownloadedLibraryResult = withContext(ioDispatcher) {
        val cleanGroup = group.trim()
        val cleanArtifact = artifact.trim()
        val cleanVersion = version.trim()
        require(cleanGroup.isNotEmpty() && cleanArtifact.isNotEmpty() && cleanVersion.isNotEmpty()) {
            "Coordonnées Maven incomplètes (group:artifact:version requis)."
        }

        val targetDir = File(mavenCacheRoot, "${sanitizeSegment(cleanGroup)}/${sanitizeSegment(cleanArtifact)}/${sanitizeSegment(cleanVersion)}")
        val existingArchive = targetDir.listFiles()
            ?.firstOrNull { it.isFile && (it.name.endsWith(".aar") || it.name.endsWith(".jar")) }

        val archiveFile = existingArchive ?: fetcher.fetchArtifactArchive(
            group = cleanGroup,
            artifact = cleanArtifact,
            version = cleanVersion,
            destDir = targetDir
        )

        val coordKey = "$cleanGroup:$cleanArtifact"
        val extracted = JarAarBytecodeIndexer.indexArchiveFile(archiveFile, coordKey)
        persistSymbolIndex(targetDir, coordKey, cleanVersion, extracted)

        DownloadedLibraryResult(
            group = cleanGroup,
            artifact = cleanArtifact,
            version = cleanVersion,
            archiveFile = archiveFile,
            extractedSymbols = extracted
        )
    }

    fun loadAllDownloadedSymbolsForLibraries(declaredCoordinates: Set<String>): List<SymbolEntry> {
        if (declaredCoordinates.isEmpty() || !mavenCacheRoot.exists()) return emptyList()
        val normalizedDeclared = declaredCoordinates.flatMap { coord ->
            listOf(
                coord,
                coord.removeSuffix("-android"),
                coord.removeSuffix("-jvm"),
                coord.removeSuffix("-desktop")
            )
        }.toHashSet()

        val results = LinkedHashMap<String, SymbolEntry>()
        mavenCacheRoot.walkTopDown()
            .filter { it.isFile && it.name == "symbols_index.json" }
            .forEach { idxFile ->
                runCatching {
                    val obj = JSONObject(idxFile.readText(Charsets.UTF_8))
                    val coord = obj.optString("coordinate")
                    val baseCoord = coord
                        .removeSuffix("-android")
                        .removeSuffix("-jvm")
                        .removeSuffix("-desktop")
                    if (normalizedDeclared.contains(coord) || normalizedDeclared.contains(baseCoord)) {
                        val arr = obj.optJSONArray("symbols") ?: return@runCatching
                        for (i in 0 until arr.length()) {
                            val item = arr.getJSONObject(i)
                            val name = item.optString("n")
                            val pkg = item.optString("p")
                            val kind = runCatching {
                                SymbolKind.valueOf(item.optString("k", "CLASS"))
                            }.getOrDefault(SymbolKind.CLASS)
                            val sym = SymbolEntry(
                                simpleName = name,
                                packageName = pkg,
                                kind = kind,
                                origin = JarAarBytecodeIndexer.classifyOrigin(pkg),
                                signatureHint = coord
                            )
                            results.putIfAbsent(sym.fqcn, sym)
                        }
                    }
                }
            }
        return results.values.toList()
    }

    fun listDownloadedCoordinates(): Set<String> {
        if (!mavenCacheRoot.exists()) return emptySet()
        val set = LinkedHashSet<String>()
        mavenCacheRoot.walkTopDown()
            .filter { it.isFile && it.name == "symbols_index.json" }
            .forEach { f ->
                runCatching {
                    val obj = JSONObject(f.readText(Charsets.UTF_8))
                    val c = obj.optString("coordinate")
                    val v = obj.optString("version")
                    if (c.isNotBlank()) set.add(if (v.isNotBlank()) "$c:$v" else c)
                }
            }
        return set
    }

    private fun persistSymbolIndex(
        dir: File,
        coordKey: String,
        version: String,
        symbols: List<SymbolEntry>
    ) {
        dir.mkdirs()
        val arr = JSONArray()
        for (s in symbols) {
            arr.put(
                JSONObject().apply {
                    put("n", s.simpleName)
                    put("p", s.packageName)
                    put("k", s.kind.name)
                }
            )
        }
        val root = JSONObject().apply {
            put("coordinate", coordKey)
            put("version", version)
            put("symbols", arr)
        }
        File(dir, "symbols_index.json").writeText(root.toString(), Charsets.UTF_8)
    }

    private fun sanitizeSegment(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9._-]"), "_")

    companion object {
        fun defaultPresetsAsSearchArtifacts(
            originLabel: String = "Catalogue Maven recommandé"
        ): List<MavenSearchArtifact> = PRESET_LIBRARIES.map { preset ->
            MavenSearchArtifact(
                group = preset.group,
                artifact = preset.artifact,
                latestVersion = preset.version,
                repositoryOrigin = originLabel,
                isMultiplatformReady = preset.isMultiplatformReady,
                recommendedTarget = preset.recommendedTarget,
                description = preset.summary
            )
        }

        private val PRESET_LIBRARIES = listOf(
            // Compose Multiplatform & Shared commonMain Libraries
            CatalogLibraryPreset(
                title = "Coil 3 Compose Multiplatform",
                group = "io.coil-kt.coil3",
                artifact = "coil-compose",
                version = "3.1.0",
                summary = "Chargement d'images asynchrone (AsyncImage) pour Jetpack Compose & CMP.",
                isMultiplatformReady = true,
                recommendedTarget = KmpTargetSourceSet.COMMON_MAIN
            ),
            CatalogLibraryPreset(
                title = "Compose Multiplatform Resources",
                group = "org.jetbrains.compose.components",
                artifact = "components-resources",
                version = "1.7.3",
                summary = "Accès multiplateforme typé aux images, polices et chaînes (Res.*).",
                isMultiplatformReady = true,
                recommendedTarget = KmpTargetSourceSet.COMMON_MAIN
            ),
            CatalogLibraryPreset(
                title = "Compose Multiplatform Material 3",
                group = "org.jetbrains.compose.material3",
                artifact = "material3",
                version = "1.7.3",
                summary = "Composants Material Design 3 partagés pour commonMain.",
                isMultiplatformReady = true,
                recommendedTarget = KmpTargetSourceSet.COMMON_MAIN
            ),
            CatalogLibraryPreset(
                title = "Ktor Client Core (KMP)",
                group = "io.ktor",
                artifact = "ktor-client-core",
                version = "3.0.3",
                summary = "Client HTTP multiplateforme asynchrone pour commonMain.",
                isMultiplatformReady = true,
                recommendedTarget = KmpTargetSourceSet.COMMON_MAIN
            ),
            CatalogLibraryPreset(
                title = "Ktor Engine OkHttp (Android / Desktop)",
                group = "io.ktor",
                artifact = "ktor-client-okhttp",
                version = "3.0.3",
                summary = "Moteur réseau OkHttp pour cibles androidMain ou desktopMain.",
                isMultiplatformReady = true,
                recommendedTarget = KmpTargetSourceSet.ANDROID_MAIN
            ),
            CatalogLibraryPreset(
                title = "Ktor Engine Darwin (iOS)",
                group = "io.ktor",
                artifact = "ktor-client-darwin",
                version = "3.0.3",
                summary = "Moteur réseau natif Apple NSURLSession pour iosMain.",
                isMultiplatformReady = true,
                recommendedTarget = KmpTargetSourceSet.IOS_MAIN
            ),
            CatalogLibraryPreset(
                title = "Coroutines Swing (Desktop JVM)",
                group = "org.jetbrains.kotlinx",
                artifact = "kotlinx-coroutines-swing",
                version = "1.9.0",
                summary = "Fournit Dispatchers.Main sur cible Compose Desktop (desktopMain).",
                isMultiplatformReady = true,
                recommendedTarget = KmpTargetSourceSet.DESKTOP_MAIN
            ),
            CatalogLibraryPreset(
                title = "Kotlinx Serialization JSON",
                group = "org.jetbrains.kotlinx",
                artifact = "kotlinx-serialization-json",
                version = "1.7.3",
                summary = "Sérialisation JSON multiplateforme rapide sans réflexion.",
                isMultiplatformReady = true,
                recommendedTarget = KmpTargetSourceSet.COMMON_MAIN
            ),
            CatalogLibraryPreset(
                title = "Kotlinx DateTime (KMP)",
                group = "org.jetbrains.kotlinx",
                artifact = "kotlinx-datetime",
                version = "0.6.1",
                summary = "Dates, fuseaux horaires et horloges multiplateformes (Instant, LocalDate).",
                isMultiplatformReady = true,
                recommendedTarget = KmpTargetSourceSet.COMMON_MAIN
            ),
            // Jetpack Compose Android Libraries
            CatalogLibraryPreset(
                title = "Jetpack Navigation 3 UI",
                group = "androidx.navigation3",
                artifact = "navigation3-ui",
                version = "1.0.1",
                summary = "Navigation déclarative moderne pour Jetpack Compose.",
                isMultiplatformReady = false,
                recommendedTarget = KmpTargetSourceSet.ANDROID_APP
            ),
            CatalogLibraryPreset(
                title = "Jetpack Compose Material Icons Extended",
                group = "androidx.compose.material",
                artifact = "material-icons-extended",
                version = "1.7.8",
                summary = "Jeu complet d'icônes vectorielles Material Design pour Compose.",
                isMultiplatformReady = false,
                recommendedTarget = KmpTargetSourceSet.ANDROID_APP
            ),
            CatalogLibraryPreset(
                title = "AndroidX WindowManager (Foldables & Desktop)",
                group = "androidx.window",
                artifact = "window",
                version = "1.5.0",
                summary = "Détection des charnières (FoldingFeature) et métriques multi-fenêtres.",
                isMultiplatformReady = false,
                recommendedTarget = KmpTargetSourceSet.ANDROID_APP
            ),
            CatalogLibraryPreset(
                title = "Jetpack Compose Animation",
                group = "androidx.compose.animation",
                artifact = "animation",
                version = "1.10.6",
                summary = "Transitions fluides, AnimatedVisibility et animateContentSize.",
                isMultiplatformReady = false,
                recommendedTarget = KmpTargetSourceSet.ANDROID_APP
            )
        )
    }
}
