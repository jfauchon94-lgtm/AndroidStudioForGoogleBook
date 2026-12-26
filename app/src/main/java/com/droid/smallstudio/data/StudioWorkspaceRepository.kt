package com.droid.smallstudio.data

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.documentfile.provider.DocumentFile
import com.droid.smallstudio.domain.autoimport.AssetLibrarySymbolCatalog
import com.droid.smallstudio.domain.autoimport.GradleBuildFileUpdater
import com.droid.smallstudio.domain.autoimport.GradleWriteResult
import com.droid.smallstudio.domain.autoimport.JarAarBytecodeIndexer
import com.droid.smallstudio.domain.autoimport.KmpTargetSourceSet
import com.droid.smallstudio.domain.autoimport.LibrarySymbolCatalog
import com.droid.smallstudio.domain.autoimport.SymbolEntry
import com.droid.smallstudio.domain.autoimport.SymbolKind
import com.droid.smallstudio.domain.autoimport.SymbolOrigin
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject

object GradleLogParser {
    private val KOTLIN_COMPILER_LINE = Regex(
        """^([ew]):\s*(?:file://)?([^\s:]+):(\d+):(\d+)\s+(.*)$"""
    )

    fun parseDiagnostics(logText: String): List<BuildDiagnostic> {
        val list = mutableListOf<BuildDiagnostic>()
        for (raw in logText.lines()) {
            val match = KOTLIN_COMPILER_LINE.matchEntire(raw.trim()) ?: continue
            val sev = if (match.groupValues[1] == "e") BuildSeverity.ERROR else BuildSeverity.WARNING
            list.add(
                BuildDiagnostic(
                    severity = sev,
                    file = match.groupValues[2].removePrefix("/"),
                    line = match.groupValues[3].toIntOrNull() ?: 1,
                    column = match.groupValues[4].toIntOrNull() ?: 1,
                    message = match.groupValues[5].trim()
                )
            )
        }
        return list
    }

    fun normalizeFingerprint(hex: String): String =
        hex.uppercase().filter { it in '0'..'9' || it in 'A'..'F' }
}

interface PrintAdapterFactory {
    fun printKotlinSource(context: Context, jobTitle: String, fileName: String, sourceCode: String): Boolean
}

class DefaultPrintAdapterFactory : PrintAdapterFactory {
    override fun printKotlinSource(
        context: Context,
        jobTitle: String,
        fileName: String,
        sourceCode: String
    ): Boolean {
        val activity = unwrapActivity(context)
            ?: throw IllegalArgumentException("PrintManager exige un Context d'Activity.")
        val printManager = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager
            ?: return false

        val lines = sourceCode.lines()
        val linesPerPage = 48
        val pageCount = ((lines.size + linesPerPage - 1) / linesPerPage).coerceAtLeast(1)

        val adapter = object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes,
                cancellationSignal: CancellationSignal?,
                callback: LayoutResultCallback,
                extras: Bundle?
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback.onLayoutCancelled()
                    return
                }
                val info = PrintDocumentInfo.Builder("$fileName.pdf")
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(pageCount)
                    .build()
                callback.onLayoutFinished(info, true)
            }

            override fun onWrite(
                pages: Array<out PageRange>,
                destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal?,
                callback: WriteResultCallback
            ) {
                val pdf = PdfDocument()
                val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                    textSize = 11f
                    color = Color.rgb(30, 41, 59)
                }
                val codePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = Typeface.MONOSPACE
                    textSize = 9.5f
                    color = Color.rgb(15, 23, 42)
                }
                try {
                    for (pageIdx in 0 until pageCount) {
                        val pageInfo = PdfDocument.PageInfo.Builder(595, 842, pageIdx + 1).create()
                        val page = pdf.startPage(pageInfo)
                        val canvas: Canvas = page.canvas
                        canvas.drawText(
                            "$fileName — Page ${pageIdx + 1}/$pageCount",
                            36f,
                            36f,
                            headerPaint
                        )
                        val startLine = pageIdx * linesPerPage
                        val endLine = (startLine + linesPerPage).coerceAtMost(lines.size)
                        var y = 62f
                        for (idx in startLine until endLine) {
                            val numbered = "%4d | %s".format(idx + 1, lines[idx].take(92))
                            canvas.drawText(numbered, 36f, y, codePaint)
                            y += 15f
                        }
                        pdf.finishPage(page)
                    }
                    FileOutputStream(destination.fileDescriptor).use { out ->
                        pdf.writeTo(out)
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    callback.onWriteFailed(e.message)
                } finally {
                    pdf.close()
                }
            }
        }

        printManager.print(jobTitle, adapter, PrintAttributes.Builder().build())
        return true
    }

    companion object {
        fun unwrapActivity(context: Context): Activity? {
            var current: Context? = context
            while (current is ContextWrapper) {
                if (current is Activity) return current
                current = current.baseContext
            }
            return current as? Activity
        }
    }
}

interface DaemonGateway {
    suspend fun checkHealth(config: DaemonPairingConfig): DaemonStatus
    suspend fun fetchRemoteIndex(config: DaemonPairingConfig): List<SymbolEntry>
    suspend fun syncGradleDependencies(
        config: DaemonPairingConfig,
        dirtyFiles: Map<String, String> = emptyMap()
    ): List<SymbolEntry> = fetchRemoteIndex(config)
    suspend fun triggerBuild(
        config: DaemonPairingConfig,
        taskName: String,
        dirtyFiles: Map<String, String>
    ): BuildRunRecord
    suspend fun listConnectedDevices(config: DaemonPairingConfig): List<ConnectedPhysicalDevice> = emptyList()
    suspend fun pairWirelessDevice(
        config: DaemonPairingConfig,
        hostPort: String,
        pairingCode: String
    ): Pair<Boolean, String> = false to "Non implémenté"
    suspend fun connectWirelessDevice(
        config: DaemonPairingConfig,
        hostPort: String
    ): Pair<Boolean, String> = false to "Non implémenté"
    suspend fun disconnectWirelessDevice(
        config: DaemonPairingConfig,
        hostPort: String
    ): Pair<Boolean, String> = false to "Non implémenté"
    suspend fun triggerHotReload(
        config: DaemonPairingConfig,
        deviceSerial: String,
        dirtyFiles: Map<String, String>
    ): HotReloadResult = HotReloadResult(
        success = false,
        deviceSerial = deviceSerial,
        transport = DeviceTransportType.USB,
        durationMs = 0L,
        message = "Non implémenté"
    )
    suspend fun restartRemoteActivity(
        config: DaemonPairingConfig,
        deviceSerial: String
    ): Pair<Boolean, String> = false to "Non implémenté"
    suspend fun requestAiFix(
        config: DaemonPairingConfig,
        filePath: String,
        code: String,
        diagnostics: List<BuildDiagnostic>,
        buildLog: String = ""
    ): AiFixResult = AiFixResult(
        success = false,
        provider = "gemini-cli-missing",
        fixedCode = null,
        message = "Gemini CLI non configuré"
    )
    suspend fun requestAiPrompt(
        config: DaemonPairingConfig,
        prompt: String,
        activeFilePath: String = "",
        activeCode: String = ""
    ): AiPromptResult = AiPromptResult(
        success = false,
        provider = "antigravity-cli-missing",
        message = "Google Antigravity CLI non configuré"
    )
    suspend fun pushToGitHub(
        config: DaemonPairingConfig,
        repoUrl: String,
        branch: String = "main",
        commitMessage: String = "",
        githubToken: String = "",
        createNewRepo: Boolean = false,
        newRepoName: String = "",
        ownerLogin: String = "jfauchon94-lgtm",
        isPrivate: Boolean = false,
        dirtyFiles: Map<String, String> = emptyMap()
    ): GitHubSyncResult = GitHubSyncResult(
        success = false,
        repoUrl = repoUrl,
        branch = branch,
        message = "Non implémenté"
    )
}

class StudioWorkspaceRepository(
    private val context: Context,
    private val printFactory: PrintAdapterFactory = DefaultPrintAdapterFactory(),
    val libraryCatalog: LibrarySymbolCatalog = AssetLibrarySymbolCatalog(context),
    val mavenLibraryManager: MavenLibraryManager = MavenLibraryManager(context),
    val localDeployer: LocalGoogleBookDeployer = AndroidPackageInstallerDeployer(context)
) {
    private val db = StudioDatabaseHelper(context)
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    private val workspacesRoot: File
        get() = File(context.filesDir, "workspaces").apply { mkdirs() }

    fun ensureSeedWorkspaces(): List<WorkspaceProject> {
        val noteFlowDir = File(workspacesRoot, "NoteFlowCompose")
        if (!noteFlowDir.exists() || noteFlowDir.listFiles().isNullOrEmpty()) {
            seedNoteFlowCompose(noteFlowDir)
        }

        val weatherCmpDir = File(workspacesRoot, "WeatherKmpStudio")
        if (!weatherCmpDir.exists() || weatherCmpDir.listFiles().isNullOrEmpty()) {
            seedWeatherKmpStudio(weatherCmpDir)
        }

        return listProjects()
    }

    fun listProjects(): List<WorkspaceProject> {
        val dirs = workspacesRoot.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
        return dirs.map { dir ->
            val isCmp = File(dir, "composeApp").exists() ||
                dir.walkTopDown().maxDepth(4).any { f ->
                    (f.isDirectory && f.name == "commonMain") ||
                        (f.isFile && (f.name.endsWith(".gradle.kts") || f.name.endsWith(".gradle")) &&
                            (f.readText().contains("org.jetbrains.compose") ||
                                f.readText().contains("org.jetbrains.kotlin.multiplatform") ||
                                f.readText().contains("kotlin(\"multiplatform\")")))
                }
            val savedSafUri = db.getPref("saf_uri_${dir.name}", "").ifBlank { null }
            WorkspaceProject(
                id = dir.name,
                name = dir.name,
                rootDirPath = dir.absolutePath,
                safTreeUri = savedSafUri,
                isComposeMultiplatform = isCmp
            )
        }
    }

    fun createNewProject(projectName: String, composeMultiplatform: Boolean): WorkspaceProject {
        val sanitized = projectName.trim().replace(Regex("[^A-Za-z0-9_-]"), "").ifBlank { "StudioApp" }
        val dir = File(workspacesRoot, sanitized)
        if (composeMultiplatform) {
            seedWeatherKmpStudio(dir, customAppName = sanitized)
        } else {
            seedNoteFlowCompose(dir, customAppName = sanitized)
        }
        return listProjects().first { it.id == sanitized }
    }

    fun listFiles(projectId: String): List<ProjectFileEntry> {
        val projDir = resolveProjectDir(projectId)
        if (!projDir.exists()) return emptyList()
        return projDir.walkTopDown()
            .filter { it.isFile && !it.name.startsWith(".") }
            .map { file ->
                val rel = file.relativeTo(projDir).invariantSeparatorsPath
                ProjectFileEntry(
                    relativePath = rel,
                    sizeBytes = file.length(),
                    lastModifiedMs = file.lastModified()
                )
            }
            .sortedBy { it.relativePath }
            .toList()
    }

    fun readAllProjectTextFiles(projectId: String): Map<String, String> {
        val projDir = resolveProjectDir(projectId)
        if (!projDir.exists()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (entry in listFiles(projectId)) {
            if (entry.relativePath.endsWith(".kt") ||
                entry.relativePath.endsWith(".kts") ||
                entry.relativePath.endsWith(".gradle") ||
                entry.relativePath.endsWith(".xml") ||
                entry.relativePath.endsWith(".toml") ||
                entry.relativePath.endsWith(".md")
            ) {
                map[entry.relativePath] = readFile(projectId, entry.relativePath)
            }
        }
        return map
    }

    fun readFile(projectId: String, relativePath: String): String {
        val target = resolveConfinedFile(projectId, relativePath)
        if (!target.isFile) return ""
        return target.readText(Charsets.UTF_8)
    }

    fun writeFile(projectId: String, relativePath: String, content: String) {
        val target = resolveConfinedFile(projectId, relativePath)
        target.parentFile?.mkdirs()
        target.writeText(content, Charsets.UTF_8)
        mirrorWriteToSafTreeIfLinked(projectId, relativePath, content)
    }

    fun locatePrimaryBuildGradlePath(projectId: String, isCmp: Boolean): String {
        val paths = listFiles(projectId).map { it.relativePath }
        if (isCmp) {
            paths.firstOrNull { it == "composeApp/build.gradle.kts" }?.let { return it }
            paths.firstOrNull { it == "shared/build.gradle.kts" }?.let { return it }
        }
        paths.firstOrNull { it == "app/build.gradle.kts" }?.let { return it }
        paths.firstOrNull { it.endsWith("/build.gradle.kts") }?.let { return it }
        paths.firstOrNull { it == "build.gradle.kts" }?.let { return it }
        return if (isCmp) "composeApp/build.gradle.kts" else "app/build.gradle.kts"
    }

    fun tryRefreshDaemonPairingFromSaf(projectId: String): DaemonPairingConfig? {
        val treeUriStr = db.getPref("saf_uri_$projectId", "").ifBlank { return null }
        return runCatching {
            val rootDoc = DocumentFile.fromTreeUri(context, Uri.parse(treeUriStr)) ?: return null
            val pairingDoc = rootDoc.findFile(".smallstudio-bridge")?.findFile("pairing.json") ?: return null
            val text = context.contentResolver.openInputStream(pairingDoc.uri)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()
            if (text.isBlank()) return null
            val obj = JSONObject(text)
            val url = obj.optString("url", "http://127.0.0.1:8443")
            val cfg = DaemonPairingConfig(
                url = url,
                certSha256 = GradleLogParser.normalizeFingerprint(obj.optString("certSha256")),
                authToken = obj.optString("authToken"),
                remoteProjectRelPath = loadDaemonConfig().remoteProjectRelPath.ifBlank { "." }
            )
            val isLocalHttp = url.startsWith("http://127.0.0.1") || url.startsWith("http://localhost")
            if (cfg.authToken.isNotBlank() && (isLocalHttp || cfg.certSha256.length == 64)) {
                saveDaemonConfig(cfg)
                cfg
            } else {
                null
            }
        }.getOrNull()
    }

    fun locateVersionCatalogTomlPath(projectId: String): String? {
        val paths = listFiles(projectId).map { it.relativePath }
        return paths.firstOrNull {
            it == "gradle/libs.versions.toml" ||
                it == "gradle/libs.version.toml" ||
                it == "libs.versions.toml" ||
                it == "libs.version.toml" ||
                it.endsWith(".versions.toml")
        }
    }

    fun detectProjectApplicationId(projectId: String): String? {
        val allText = readAllProjectTextFiles(projectId)
        val appIdRegex = Regex("""applicationId\s*(?:=|\s)\s*["']([A-Za-z0-9_.]+)["']""")
        for ((path, content) in allText) {
            if (path.endsWith(".gradle.kts") || path.endsWith(".gradle")) {
                appIdRegex.find(content)?.groupValues?.getOrNull(1)?.let { return it }
            }
        }
        val manifestPkgRegex = Regex("""package\s*=\s*["']([A-Za-z0-9_.]+)["']""")
        for ((path, content) in allText) {
            if (path.endsWith("AndroidManifest.xml")) {
                manifestPkgRegex.find(content)?.groupValues?.getOrNull(1)?.let { return it }
            }
        }
        val nsRegex = Regex("""namespace\s*(?:=|\s)\s*["']([A-Za-z0-9_.]+)["']""")
        for ((path, content) in allText) {
            if (path.endsWith(".gradle.kts") || path.endsWith(".gradle")) {
                nsRegex.find(content)?.groupValues?.getOrNull(1)?.let { return it }
            }
        }
        return null
    }

    fun addLibraryToProjectBuildFiles(
        projectId: String,
        group: String,
        artifact: String,
        version: String,
        isComposeMultiplatform: Boolean,
        targetSourceSet: KmpTargetSourceSet,
        useVersionCatalogIfPresent: Boolean = true
    ): Pair<String, GradleWriteResult> {
        val buildGradlePath = locatePrimaryBuildGradlePath(projectId, isComposeMultiplatform)
        val currentBuildScript = readFile(projectId, buildGradlePath)
        val tomlPath = if (useVersionCatalogIfPresent) locateVersionCatalogTomlPath(projectId) else null
        val existingToml = tomlPath?.let { readFile(projectId, it) }

        val writeRes = GradleBuildFileUpdater.addLibraryDependency(
            buildGradleContent = currentBuildScript,
            group = group,
            artifact = artifact,
            version = version,
            isComposeMultiplatform = isComposeMultiplatform,
            targetSourceSet = targetSourceSet,
            existingTomlContent = existingToml
        )

        if (!writeRes.alreadyPresent) {
            if (tomlPath != null && writeRes.updatedToml != null) {
                writeFile(projectId, tomlPath, writeRes.updatedToml)
            }
            writeFile(projectId, buildGradlePath, writeRes.updatedBuildGradle)
        }
        return buildGradlePath to writeRes
    }

    private fun mirrorWriteToSafTreeIfLinked(projectId: String, relativePath: String, content: String) {
        val safUriStr = db.getPref("saf_uri_$projectId", "")
        if (safUriStr.isBlank()) return
        runCatching {
            var currentDir = DocumentFile.fromTreeUri(context, Uri.parse(safUriStr)) ?: return
            val parts = relativePath.trim('/').split('/').filter { it.isNotEmpty() }
            if (parts.isEmpty()) return
            for (folderName in parts.dropLast(1)) {
                currentDir = currentDir.findFile(folderName)
                    ?: currentDir.createDirectory(folderName)
                    ?: return
            }
            val leafName = parts.last()
            val targetDoc = currentDir.findFile(leafName)
                ?: currentDir.createFile("text/plain", leafName)
                ?: return
            context.contentResolver.openOutputStream(targetDoc.uri, "wt")?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
            }
        }
    }

    fun deleteFile(projectId: String, relativePath: String): Boolean {
        val target = resolveConfinedFile(projectId, relativePath)
        return target.exists() && target.delete()
    }

    fun copyOrMoveFile(
        projectId: String,
        sourceRelPath: String,
        targetFolder: String,
        move: Boolean = false
    ): String {
        val src = resolveConfinedFile(projectId, sourceRelPath)
        require(src.isFile) { "Fichier source introuvable: $sourceRelPath" }
        val cleanFolder = targetFolder.trim('/')
        val destRel = if (cleanFolder.isEmpty()) src.name else "$cleanFolder/${src.name}"
        val dst = resolveConfinedFile(projectId, destRel)
        if (src.canonicalPath == dst.canonicalPath) return destRel
        dst.parentFile?.mkdirs()
        src.copyTo(dst, overwrite = true)
        if (move) {
            src.delete()
        }
        return destRel
    }

    fun resolvePhysicalFile(projectId: String, relativePath: String): File =
        resolveConfinedFile(projectId, relativePath)

    fun importStreamIntoProject(
        projectId: String,
        targetFolder: String,
        displayName: String,
        input: InputStream,
        expectedMinNonEmpty: Boolean = false
    ): ProjectFileEntry {
        val safeName = displayName.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "Imported_${System.currentTimeMillis()}.kt" }
        val cleanFolder = targetFolder.trim('/')
        val destRel = if (cleanFolder.isEmpty()) safeName else "$cleanFolder/$safeName"
        val destFile = resolveConfinedFile(projectId, destRel)
        destFile.parentFile?.mkdirs()

        val tempFile = File(destFile.parentFile, ".${safeName}.tmp")
        var copiedBytes = 0L
        try {
            input.use { inStream ->
                tempFile.outputStream().use { outStream ->
                    copiedBytes = inStream.copyTo(outStream)
                }
            }
            if (expectedMinNonEmpty && copiedBytes <= 0L) {
                tempFile.delete()
                throw IllegalStateException("Flux importé vide (0 octet)")
            }
            if (destFile.exists()) destFile.delete()
            check(tempFile.renameTo(destFile)) { "Impossible de finaliser la copie locale" }
        } catch (e: Exception) {
            tempFile.delete()
            throw e
        }

        return ProjectFileEntry(
            relativePath = destRel,
            sizeBytes = destFile.length(),
            lastModifiedMs = destFile.lastModified()
        )
    }

    fun importSafProjectTree(treeUri: Uri): Pair<WorkspaceProject, DaemonPairingConfig?> {
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IllegalArgumentException("Impossible d'ouvrir l'arborescence SAF")
        val rawName = rootDoc.name ?: "ProjetExterne"
        val projectId = rawName.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "ProjetSAF" }
        val destDir = File(workspacesRoot, projectId).apply { mkdirs() }
        db.putPref("saf_uri_$projectId", treeUri.toString())

        var discoveredPairing: DaemonPairingConfig? = null
        val bridgeDir = rootDoc.findFile(".smallstudio-bridge")
        val pairingDoc = bridgeDir?.findFile("pairing.json")
        if (pairingDoc != null) {
            runCatching {
                val text = context.contentResolver.openInputStream(pairingDoc.uri)
                    ?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }
                    .orEmpty()
                val obj = JSONObject(text)
                discoveredPairing = DaemonPairingConfig(
                    url = obj.optString("url", "https://127.0.0.1:8443"),
                    certSha256 = GradleLogParser.normalizeFingerprint(obj.optString("certSha256")),
                    authToken = obj.optString("authToken"),
                    remoteProjectRelPath = "."
                ).also { saveDaemonConfig(it) }
            }
        }

        val classpathDoc = bridgeDir?.findFile("classpath-index.json")
        if (classpathDoc != null) {
            runCatching {
                val cpText = context.contentResolver.openInputStream(classpathDoc.uri)
                    ?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }
                    .orEmpty()
                if (cpText.isNotBlank()) {
                    File(destDir, ".studio-synced-symbols.json").writeText(cpText, Charsets.UTF_8)
                }
            }
        }

        val skipNames = setOf(".git", ".gradle", "build", ".kotlin", ".idea", ".smallstudio-bridge")

        fun copyTreeRecursive(docDir: DocumentFile, relPrefix: String, depth: Int) {
            if (depth > 9) return
            for (child in docDir.listFiles()) {
                val cname = child.name ?: continue
                if (skipNames.contains(cname)) continue
                val childRel = if (relPrefix.isEmpty()) cname else "$relPrefix/$cname"
                if (child.isDirectory) {
                    copyTreeRecursive(child, childRel, depth + 1)
                } else if (cname.endsWith(".kt") ||
                    cname.endsWith(".kts") ||
                    cname.endsWith(".gradle") ||
                    cname.endsWith(".xml") ||
                    cname.endsWith(".toml") ||
                    cname.endsWith(".properties") ||
                    cname.endsWith(".md") ||
                    cname.endsWith(".jar") ||
                    cname.endsWith(".aar")
                ) {
                    context.contentResolver.openInputStream(child.uri)?.use { inStream ->
                        val outTarget = File(destDir, childRel)
                        outTarget.parentFile?.mkdirs()
                        outTarget.outputStream().use { out -> inStream.copyTo(out) }
                    }
                }
            }
        }

        copyTreeRecursive(rootDoc, "", 0)
        val project = listProjects().first { it.id == projectId }
        return project to discoveredPairing
    }

    fun exportWorkspaceSnapshotJson(
        projectId: String,
        openTabs: List<String>,
        activeFile: String?
    ): String {
        val project = listProjects().firstOrNull { it.id == projectId }
            ?: WorkspaceProject(projectId, projectId, resolveProjectDir(projectId).absolutePath)
        val files = readAllProjectTextFiles(projectId)
        val snapshot = WorkspaceSnapshot(
            exportedAtEpochMs = System.currentTimeMillis(),
            projectName = project.name,
            isComposeMultiplatform = project.isComposeMultiplatform,
            openTabs = openTabs,
            activeFile = activeFile,
            files = files
        )
        return json.encodeToString(snapshot)
    }

    fun importWorkspaceSnapshotJson(jsonString: String): WorkspaceProject {
        val snapshot = json.decodeFromString<WorkspaceSnapshot>(jsonString)
        val projectId = snapshot.projectName.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "RestoredWorkspace" }
        val projDir = File(workspacesRoot, projectId).apply { mkdirs() }
        for ((relPath, content) in snapshot.files) {
            val f = resolveConfinedFile(projectId, relPath)
            f.parentFile?.mkdirs()
            f.writeText(content, Charsets.UTF_8)
        }
        return listProjects().first { it.id == projectId }
    }

    fun recordBuildRun(record: BuildRunRecord): Long = db.insertBuildRun(record)

    fun getBuildHistory(projectName: String): List<BuildRunRecord> = db.queryBuildRuns(projectName)

    fun saveDaemonConfig(config: DaemonPairingConfig) {
        val normalized = config.copy(
            certSha256 = GradleLogParser.normalizeFingerprint(config.certSha256)
        )
        db.putPref("daemon_config_json", json.encodeToString(normalized))
    }

    fun loadDaemonConfig(): DaemonPairingConfig {
        val raw = db.getPref("daemon_config_json", "")
        if (raw.isBlank()) return DaemonPairingConfig()
        return runCatching { json.decodeFromString<DaemonPairingConfig>(raw) }
            .getOrDefault(DaemonPairingConfig())
    }

    fun saveUiPreference(key: String, value: String) = db.putPref(key, value)

    fun loadUiPreference(key: String, defaultValue: String): String = db.getPref(key, defaultValue)

    fun scanLocalProjectArchives(projectId: String): List<SymbolEntry> {
        val projDir = resolveProjectDir(projectId)
        if (!projDir.exists()) return emptyList()
        val results = LinkedHashMap<String, SymbolEntry>()
        projDir.walkTopDown()
            .filter { it.isFile && (it.name.endsWith(".jar", true) || it.name.endsWith(".aar", true)) }
            .forEach { arch ->
                for (sym in JarAarBytecodeIndexer.indexArchiveFile(arch, arch.name)) {
                    results.putIfAbsent(sym.fqcn, sym)
                }
            }
        for (synced in loadSyncedExternalSymbols(projectId)) {
            results.putIfAbsent(synced.fqcn, synced)
        }
        return results.values.toList()
    }

    fun saveSyncedExternalSymbols(projectId: String, symbols: List<SymbolEntry>) {
        val projDir = resolveProjectDir(projectId).apply { mkdirs() }
        val arr = org.json.JSONArray()
        for (s in symbols) {
            arr.put(
                JSONObject().apply {
                    put("simpleName", s.simpleName)
                    put("packageName", s.packageName)
                    put("kind", s.kind.name)
                    put("file", s.signatureHint)
                }
            )
        }
        val root = JSONObject().apply { put("symbols", arr) }
        File(projDir, ".studio-synced-symbols.json").writeText(root.toString(), Charsets.UTF_8)
    }

    fun loadSyncedExternalSymbols(projectId: String): List<SymbolEntry> {
        val cacheFile = File(resolveProjectDir(projectId), ".studio-synced-symbols.json")
        if (!cacheFile.isFile) return emptyList()
        return runCatching {
            val obj = JSONObject(cacheFile.readText(Charsets.UTF_8))
            val arr = obj.optJSONArray("symbols") ?: return@runCatching emptyList()
            val list = ArrayList<SymbolEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                val kind = runCatching {
                    SymbolKind.valueOf(item.optString("kind", "CLASS"))
                }.getOrDefault(SymbolKind.CLASS)
                val pkg = item.optString("packageName")
                val origin = when {
                    pkg.startsWith("androidx.compose.") -> SymbolOrigin.JETPACK_COMPOSE
                    pkg.startsWith("org.jetbrains.compose.") -> SymbolOrigin.COMPOSE_MULTIPLATFORM
                    else -> SymbolOrigin.EXTERNAL_LIBRARY
                }
                list.add(
                    SymbolEntry(
                        simpleName = item.optString("simpleName"),
                        packageName = pkg,
                        kind = kind,
                        origin = origin,
                        signatureHint = item.optString("file")
                    )
                )
            }
            list
        }.getOrDefault(emptyList())
    }

    fun printFile(activityContext: Context, fileName: String, content: String): Boolean {
        if (DefaultPrintAdapterFactory.unwrapActivity(activityContext) == null) {
            throw IllegalArgumentException("Un Context d'Activity est requis pour imprimer en PDF.")
        }
        return printFactory.printKotlinSource(
            context = activityContext,
            jobTitle = "Android Studio for GoogleBook - $fileName",
            fileName = fileName,
            sourceCode = content
        )
    }

    private fun resolveProjectDir(projectId: String): File {
        val safeId = projectId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(workspacesRoot, safeId)
    }

    private fun resolveConfinedFile(projectId: String, relativePath: String): File {
        val projDir = resolveProjectDir(projectId).canonicalFile
        val candidate = File(projDir, relativePath.trimStart('/', '\\')).canonicalFile
        val rootPath = projDir.path
        require(candidate.path == rootPath || candidate.path.startsWith(rootPath + File.separator)) {
            "Chemin interdit en dehors du projet: $relativePath"
        }
        return candidate
    }

    private fun seedNoteFlowCompose(dir: File, customAppName: String = "NoteFlowCompose") {
        dir.mkdirs()
        File(dir, "gradle/libs.versions.toml").apply {
            parentFile?.mkdirs()
            writeText(
                """
                [versions]
                composeBom = "2026.03.01"
                activityCompose = "1.13.0"
                lifecycle = "2.10.0"
                window = "1.5.0"
                coroutines = "1.9.0"
                serialization = "1.7.3"

                [libraries]
                androidx-compose-bom = { group = "androidx.compose", name = "compose-bom", version.ref = "composeBom" }
                androidx-compose-ui = { group = "androidx.compose.ui", name = "ui" }
                androidx-compose-foundation = { group = "androidx.compose.foundation", name = "foundation" }
                androidx-compose-animation = { group = "androidx.compose.animation", name = "animation" }
                androidx-compose-material3 = { group = "androidx.compose.material3", name = "material3" }
                androidx-activity-compose = { module = "androidx.activity:activity-compose", version.ref = "activityCompose" }
                androidx-lifecycle-runtime-compose = { module = "androidx.lifecycle:lifecycle-runtime-compose", version.ref = "lifecycle" }
                androidx-lifecycle-viewmodel-compose = { module = "androidx.lifecycle:lifecycle-viewmodel-compose", version.ref = "lifecycle" }
                androidx-window = { module = "androidx.window:window", version.ref = "window" }
                kotlinx-coroutines-android = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-android", version.ref = "coroutines" }
                kotlinx-serialization-json = { module = "org.jetbrains.kotlinx:kotlinx-serialization-json", version.ref = "serialization" }
                """.trimIndent() + "\n"
            )
        }
        File(dir, "settings.gradle.kts").writeText(
            """
            rootProject.name = "$customAppName"
            include(":app")
            """.trimIndent() + "\n"
        )
        File(dir, "app/build.gradle.kts").apply {
            parentFile?.mkdirs()
            writeText(
                """
                plugins {
                    id("com.android.application")
                    id("org.jetbrains.kotlin.plugin.compose")
                }

                android {
                    namespace = "com.noteflow.app"
                    compileSdk = 36
                    defaultConfig {
                        applicationId = "com.noteflow.app"
                        minSdk = 26
                        targetSdk = 36
                        versionCode = 1
                        versionName = "1.0.0"
                    }
                }

                dependencies {
                    implementation(platform(libs.androidx.compose.bom))
                    implementation(libs.androidx.compose.ui)
                    implementation(libs.androidx.compose.foundation)
                    implementation(libs.androidx.compose.animation)
                    implementation(libs.androidx.compose.material3)
                    implementation(libs.androidx.activity.compose)
                    implementation(libs.androidx.lifecycle.runtime.compose)
                    implementation(libs.androidx.lifecycle.viewmodel.compose)
                    implementation(libs.androidx.window)
                    implementation(libs.kotlinx.coroutines.android)
                    implementation(libs.kotlinx.serialization.json)
                }
                """.trimIndent() + "\n"
            )
        }
        File(dir, "app/src/main/java/com/noteflow/model/NoteItem.kt").apply {
            parentFile?.mkdirs()
            writeText(
                """
                package com.noteflow.model

                enum class NotePriority(val label: String) {
                    HIGH("Haute"),
                    NORMAL("Normale"),
                    LOW("Basse")
                }

                data class NoteItem(
                    val id: String,
                    val title: String,
                    val summary: String,
                    val priority: NotePriority = NotePriority.NORMAL,
                    val pinned: Boolean = false
                )
                """.trimIndent() + "\n"
            )
        }
        File(dir, "app/src/main/java/com/noteflow/ui/components/PriorityBadge.kt").apply {
            parentFile?.mkdirs()
            writeText(
                """
                package com.noteflow.ui.components

                import androidx.compose.foundation.layout.padding
                import androidx.compose.material3.MaterialTheme
                import androidx.compose.material3.Surface
                import androidx.compose.material3.Text
                import androidx.compose.runtime.Composable
                import androidx.compose.ui.Modifier
                import androidx.compose.ui.unit.dp
                import com.noteflow.model.NotePriority

                @Composable
                fun PriorityBadge(priority: NotePriority, modifier: Modifier = Modifier) {
                    Surface(
                        modifier = modifier,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = priority.label,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
                """.trimIndent() + "\n"
            )
        }
        File(dir, "app/src/main/java/com/noteflow/ui/NoteDashboardScreen.kt").apply {
            parentFile?.mkdirs()
            writeText(
                """
                package com.noteflow.ui

                import androidx.compose.foundation.layout.Arrangement
                import androidx.compose.foundation.layout.Column
                import androidx.compose.foundation.layout.Row
                import androidx.compose.foundation.layout.fillMaxSize
                import androidx.compose.foundation.layout.fillMaxWidth
                import androidx.compose.foundation.layout.padding
                import androidx.compose.foundation.lazy.LazyColumn
                import androidx.compose.foundation.lazy.items
                import androidx.compose.material3.Button
                import androidx.compose.material3.Card
                import androidx.compose.material3.MaterialTheme
                import androidx.compose.material3.Scaffold
                import androidx.compose.material3.Text
                import androidx.compose.runtime.Composable
                import androidx.compose.runtime.getValue
                import androidx.compose.runtime.mutableStateOf
                import androidx.compose.runtime.saveable.rememberSaveable
                import androidx.compose.runtime.setValue
                import androidx.compose.ui.Alignment
                import androidx.compose.ui.Modifier
                import androidx.compose.ui.tooling.preview.Preview
                import androidx.compose.ui.unit.dp
                import com.noteflow.model.NoteItem
                import com.noteflow.model.NotePriority
                import com.noteflow.ui.components.PriorityBadge

                @Preview
                @Composable
                fun NoteDashboardScreen() {
                    var filterPinned by rememberSaveable { mutableStateOf(false) }
                    val notes = listOf(
                        NoteItem("n1", "Architecture Adaptive GoogleBook", "Configurer NavigationRail et panneaux redimensionnables.", NotePriority.HIGH, pinned = true),
                        NoteItem("n2", "Synchronisation Démon Gradle", "Vérifier l'empreinte SHA-256 TLS du serveur local.", NotePriority.NORMAL, pinned = false)
                    )
                    val visible = if (filterPinned) notes.filter { it.pinned } else notes

                    Scaffold { innerPadding ->
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Notes d'ingénierie", style = MaterialTheme.typography.headlineSmall)
                                Button(onClick = { filterPinned = !filterPinned }) {
                                    Text(if (filterPinned) "Toutes" else "Épinglées")
                                }
                            }

                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(visible) { note ->
                                    Card(modifier = Modifier.fillMaxWidth()) {
                                        Column(modifier = Modifier.padding(16.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Text(note.title, style = MaterialTheme.typography.titleMedium)
                                                PriorityBadge(priority = note.priority)
                                            }
                                            Text(
                                                text = note.summary,
                                                modifier = Modifier.padding(top = 6.dp),
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                """.trimIndent() + "\n"
            )
        }
    }

    private fun seedWeatherKmpStudio(dir: File, customAppName: String = "WeatherKmpStudio") {
        dir.mkdirs()
        File(dir, "settings.gradle.kts").writeText(
            """
            rootProject.name = "$customAppName"
            include(":composeApp")
            """.trimIndent() + "\n"
        )
        File(dir, "composeApp/build.gradle.kts").apply {
            parentFile?.mkdirs()
            writeText(
                """
                plugins {
                    id("org.jetbrains.kotlin.multiplatform")
                    id("org.jetbrains.compose")
                    id("org.jetbrains.kotlin.plugin.compose")
                }

                kotlin {
                    androidTarget()
                    jvm("desktop")
                    sourceSets {
                        commonMain.dependencies {
                            implementation("org.jetbrains.compose.material3:material3:1.7.3")
                            implementation("org.jetbrains.compose.components:components-resources:1.7.3")
                        }
                    }
                }
                """.trimIndent() + "\n"
            )
        }
        File(dir, "composeApp/src/commonMain/kotlin/com/weatherkmp/domain/ForecastSnapshot.kt").apply {
            parentFile?.mkdirs()
            writeText(
                """
                package com.weatherkmp.domain

                data class ForecastSnapshot(
                    val city: String,
                    val celsius: Int,
                    val windKmh: Int,
                    val condition: String
                )

                object ForecastFormatter {
                    fun formatSummary(snapshot: ForecastSnapshot): String =
                        "${'$'}{snapshot.city} : ${'$'}{snapshot.celsius}°C (${'$'}{snapshot.condition})"
                }
                """.trimIndent() + "\n"
            )
        }
        File(dir, "composeApp/src/commonMain/kotlin/com/weatherkmp/ui/ForecastBoard.kt").apply {
            parentFile?.mkdirs()
            writeText(
                """
                package com.weatherkmp.ui

                import androidx.compose.foundation.layout.Arrangement
                import androidx.compose.foundation.layout.Column
                import androidx.compose.foundation.layout.Row
                import androidx.compose.foundation.layout.fillMaxWidth
                import androidx.compose.foundation.layout.padding
                import androidx.compose.material3.Card
                import androidx.compose.material3.MaterialTheme
                import androidx.compose.material3.Text
                import androidx.compose.runtime.Composable
                import androidx.compose.ui.Modifier
                import androidx.compose.ui.unit.dp
                import com.weatherkmp.domain.ForecastFormatter
                import com.weatherkmp.domain.ForecastSnapshot

                @Composable
                fun ForecastBoard(stations: List<ForecastSnapshot>) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("Stations Compose Multiplatform", style = MaterialTheme.typography.titleLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            stations.forEach { station ->
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Text(ForecastFormatter.formatSummary(station))
                                        Text("Vent : ${'$'}{station.windKmh} km/h")
                                    }
                                }
                            }
                        }
                    }
                }
                """.trimIndent() + "\n"
            )
        }
    }
}
