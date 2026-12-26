package com.droid.smallstudio.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.droid.smallstudio.domain.autoimport.SymbolEntry
import com.droid.smallstudio.domain.autoimport.SymbolKind
import com.droid.smallstudio.domain.autoimport.SymbolOrigin
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

interface NetworkConnectivityObserver {
    fun observeOnlineStatus(): Flow<Boolean>
}

class DefaultNetworkConnectivityObserver(private val context: Context) : NetworkConnectivityObserver {
    override fun observeOnlineStatus(): Flow<Boolean> = callbackFlow {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            trySend(false)
            close()
            return@callbackFlow
        }

        fun currentOnline(): Boolean {
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }

        trySend(currentOnline())

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(true)
            }

            override fun onLost(network: Network) {
                trySend(currentOnline())
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                trySend(currentOnline())
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(callback) }
        awaitClose {
            runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }
}

/**
 * Zero-config, zero-TLS daemon gateway:
 * 1. Connects automatically in plain HTTP to local loopback (`http://127.0.0.1:8443` / `http://localhost:8443`).
 * 2. Falls back transparently to the SAF shared-folder bridge (`.smallstudio-bridge`) when available.
 * 3. No TLS certificates, no SHA-256 fingerprints, no Bearer tokens, no manual pairing.
 */
class HttpsAndSafDaemonGateway(
    private val context: Context,
    private val safBridgeUriProvider: () -> String? = { null },
    @Suppress("unused")
    private val pairingRefresher: () -> DaemonPairingConfig? = { null }
) : DaemonGateway {

    private fun candidateLocalBaseUrls(config: DaemonPairingConfig): List<String> {
        val urls = linkedSetOf<String>()
        val configured = config.url.trim().trimEnd('/')
        if (configured.startsWith("http://127.0.0.1") || configured.startsWith("http://localhost")) {
            urls.add(configured)
        }
        urls.add("http://127.0.0.1:8443")
        urls.add("http://localhost:8443")
        return urls.toList()
    }

    override suspend fun checkHealth(config: DaemonPairingConfig): DaemonStatus =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().apply {
                put("project", config.remoteProjectRelPath)
            }
            val result = runCatching {
                callDaemonJson(
                    config = config,
                    method = "GET",
                    path = "/api/health",
                    safAction = "health",
                    payload = payload,
                    timeoutMs = 3_500
                )
            }
            result.fold(
                onSuccess = { (data, usedBaseUrl) ->
                    DaemonStatus(
                        connected = data.optString("status") == "ok",
                        transportLabel = if (usedBaseUrl != null) {
                            "Connexion locale automatique ($usedBaseUrl)"
                        } else {
                            "Passerelle dossier partagé (.smallstudio-bridge)"
                        },
                        vmArch = data.optString("vmArch", "aarch64"),
                        lowMemoryGuard = data.optBoolean("lowMemoryGuardActive", false),
                        detailMessage = "Démon Linux VM connecté automatiquement"
                    )
                },
                onFailure = { err ->
                    DaemonStatus(
                        connected = false,
                        transportLabel = "Hors-ligne (vérificateur local)",
                        detailMessage = "Démon injoignable (${err.message ?: "aucune réponse"}). Ouvrez le Terminal Linux pour le démarrer automatiquement."
                    )
                }
            )
        }

    override suspend fun fetchRemoteIndex(config: DaemonPairingConfig): List<SymbolEntry> =
        fetchOrSyncRemoteIndex(config, downloadMissing = false, dirtyFiles = emptyMap())

    override suspend fun syncGradleDependencies(
        config: DaemonPairingConfig,
        dirtyFiles: Map<String, String>
    ): List<SymbolEntry> =
        fetchOrSyncRemoteIndex(config, downloadMissing = true, dirtyFiles = dirtyFiles)

    private suspend fun fetchOrSyncRemoteIndex(
        config: DaemonPairingConfig,
        downloadMissing: Boolean,
        dirtyFiles: Map<String, String>
    ): List<SymbolEntry> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("project", config.remoteProjectRelPath)
            if (dirtyFiles.isNotEmpty()) {
                val dirtyObj = JSONObject()
                for ((k, v) in dirtyFiles) dirtyObj.put(k, v)
                put("dirtyFiles", dirtyObj)
            }
        }
        val endpoint = if (downloadMissing) "/api/sync" else "/api/index"
        val actionName = if (downloadMissing) "sync" else "index"
        val timeout = if (downloadMissing) 120_000 else 15_000

        val dataObj = runCatching {
            callDaemonJson(
                config = config,
                method = "POST",
                path = endpoint,
                safAction = actionName,
                payload = payload,
                timeoutMs = timeout
            ).first
        }.getOrNull() ?: return@withContext emptyList()

        val arr = dataObj.optJSONArray("symbols") ?: return@withContext emptyList()
        val list = mutableListOf<SymbolEntry>()
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            val kind = runCatching {
                SymbolKind.valueOf(item.optString("kind", "CLASS"))
            }.getOrDefault(SymbolKind.CLASS)
            val pkg = item.optString("packageName")
            val fileHint = item.optString("file")
            val origin = when {
                fileHint.endsWith(".kt") -> SymbolOrigin.PROJECT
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
                    signatureHint = fileHint
                )
            )
        }
        list
    }

    override suspend fun triggerBuild(
        config: DaemonPairingConfig,
        taskName: String,
        dirtyFiles: Map<String, String>
    ): BuildRunRecord = withContext(Dispatchers.IO) {
        val dirtyJson = JSONObject()
        for ((path, content) in dirtyFiles) {
            dirtyJson.put(path, content)
        }
        val reqJson = JSONObject().apply {
            put("project", config.remoteProjectRelPath)
            put("task", taskName)
            put("dirtyFiles", dirtyJson)
        }

        val buildAttempt = runCatching {
            val (res, usedBaseUrl) = callDaemonJson(
                config = config,
                method = "POST",
                path = "/api/build",
                safAction = "build",
                payload = reqJson,
                timeoutMs = 180_000
            )
            val apkJson = res.optJSONObject("apk")
            val apkArtifact = if (apkJson != null) {
                if (usedBaseUrl != null) {
                    downloadApkFromLocalHttp(usedBaseUrl, config.remoteProjectRelPath, apkJson)
                } else {
                    safBridgeUriProvider()?.let { copySafStagedApkToCache(it, apkJson) }
                }
            } else {
                null
            }
            parseBuildResponse(config.remoteProjectRelPath, taskName, res, apkArtifact)
        }

        buildAttempt.getOrElse { err ->
            if (err is DaemonHttpStatusException) {
                BuildRunRecord(
                    projectName = config.remoteProjectRelPath,
                    taskName = taskName,
                    success = false,
                    durationMs = 0L,
                    timestampMs = System.currentTimeMillis(),
                    logOutput = "> Erreur renvoyée par le démon Linux VM (connecté) : ${err.message}",
                    diagnostics = emptyList(),
                    apk = null
                )
            } else {
                runLocalStaticVerification(
                    projectName = config.remoteProjectRelPath,
                    taskName = taskName,
                    files = dirtyFiles,
                    transportErrorDetail = err.message.orEmpty()
                )
            }
        }
    }

    override suspend fun listConnectedDevices(config: DaemonPairingConfig): List<ConnectedPhysicalDevice> =
        withContext(Dispatchers.IO) {
            val resObj = runCatching {
                callDaemonJson(
                    config = config,
                    method = "GET",
                    path = "/api/devices",
                    safAction = "devices",
                    payload = JSONObject(),
                    timeoutMs = 10_000
                ).first
            }.getOrNull() ?: return@withContext emptyList()

            parseDevicesArray(resObj.optJSONArray("devices"))
        }

    override suspend fun pairWirelessDevice(
        config: DaemonPairingConfig,
        hostPort: String,
        pairingCode: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("hostPort", hostPort.trim())
            put("pairingCode", pairingCode.trim())
        }
        val resObj = runCatching {
            callDaemonJson(
                config = config,
                method = "POST",
                path = "/api/devices/pair",
                safAction = "device_pair",
                payload = body,
                timeoutMs = 25_000
            ).first
        }.getOrElse { err ->
            return@withContext false to "Échec d'appairage Wi-Fi : ${err.message}"
        }
        resObj.optBoolean("paired", false) to resObj.optString("message", "Appairage terminé")
    }

    override suspend fun connectWirelessDevice(
        config: DaemonPairingConfig,
        hostPort: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("hostPort", hostPort.trim())
        }
        val resObj = runCatching {
            callDaemonJson(
                config = config,
                method = "POST",
                path = "/api/devices/connect",
                safAction = "device_connect",
                payload = body,
                timeoutMs = 20_000
            ).first
        }.getOrElse { err ->
            return@withContext false to "Échec de connexion Wi-Fi : ${err.message}"
        }
        resObj.optBoolean("connected", false) to resObj.optString("message", "Connexion Wi-Fi terminée")
    }

    override suspend fun disconnectWirelessDevice(
        config: DaemonPairingConfig,
        hostPort: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("hostPort", hostPort.trim())
        }
        val resObj = runCatching {
            callDaemonJson(
                config = config,
                method = "POST",
                path = "/api/devices/disconnect",
                safAction = "device_disconnect",
                payload = body,
                timeoutMs = 12_000
            ).first
        }.getOrElse { err ->
            return@withContext false to "Échec de déconnexion : ${err.message}"
        }
        resObj.optBoolean("disconnected", false) to resObj.optString("message", "Appareil déconnecté")
    }

    override suspend fun triggerHotReload(
        config: DaemonPairingConfig,
        deviceSerial: String,
        dirtyFiles: Map<String, String>
    ): HotReloadResult = withContext(Dispatchers.IO) {
        val dirtyJson = JSONObject()
        for ((path, content) in dirtyFiles) {
            dirtyJson.put(path, content)
        }
        val body = JSONObject().apply {
            put("project", config.remoteProjectRelPath)
            put("deviceSerial", deviceSerial)
            put("dirtyFiles", dirtyJson)
        }
        val fallbackTransport = if (deviceSerial.contains(':')) {
            DeviceTransportType.WIFI
        } else {
            DeviceTransportType.USB
        }

        val (resObj, usedBaseUrl) = runCatching {
            callDaemonJson(
                config = config,
                method = "POST",
                path = "/api/hot-reload",
                safAction = "hot_reload",
                payload = body,
                timeoutMs = 180_000
            )
        }.getOrElse { err ->
            return@withContext HotReloadResult(
                success = false,
                deviceSerial = deviceSerial,
                transport = fallbackTransport,
                durationMs = 0L,
                reloadSequence = 0,
                message = "Hot Reload indisponible (${err.message}). Ouvrez le Terminal Linux pour démarrer le démon."
            )
        }

        val transport = runCatching {
            DeviceTransportType.valueOf(resObj.optString("transport", fallbackTransport.name))
        }.getOrDefault(fallbackTransport)

        val diagnostics = mutableListOf<BuildDiagnostic>()
        val diagArr = resObj.optJSONArray("diagnostics")
        if (diagArr != null) {
            for (i in 0 until diagArr.length()) {
                val d = diagArr.getJSONObject(i)
                val sev = if (d.optString("severity") == "ERROR") BuildSeverity.ERROR else BuildSeverity.WARNING
                diagnostics.add(
                    BuildDiagnostic(
                        severity = sev,
                        file = d.optString("file"),
                        line = d.optInt("line", 1),
                        column = d.optInt("column", 1),
                        message = d.optString("message")
                    )
                )
            }
        }

        val apkJson = resObj.optJSONObject("apk")
        val apkArtifact = if (apkJson != null) {
            if (usedBaseUrl != null) {
                downloadApkFromLocalHttp(usedBaseUrl, config.remoteProjectRelPath, apkJson)
            } else {
                safBridgeUriProvider()?.let { copySafStagedApkToCache(it, apkJson) }
            }
        } else {
            null
        }

        val patchJson = resObj.optJSONObject("patch")
        val patchLocalPath = if (patchJson != null && usedBaseUrl != null) {
            downloadHotReloadPatchFromLocalHttp(usedBaseUrl, config.remoteProjectRelPath, patchJson)
        } else {
            null
        }

        HotReloadResult(
            success = resObj.optBoolean("success", false),
            deviceSerial = resObj.optString("deviceSerial", deviceSerial),
            transport = transport,
            durationMs = resObj.optLong("durationMs", 0L),
            reloadSequence = resObj.optInt("reloadSequence", 0),
            message = resObj.optString("message", "Hot Reload terminé"),
            diagnostics = diagnostics,
            apk = apkArtifact,
            injectionMode = resObj.optString("injectionMode", if (apkArtifact == null) "CODE_INJECTION" else "FULL_INSTALL"),
            injectedBytes = resObj.optLong("injectedBytes", 0L),
            targetPackageId = resObj.optString("targetPackageId").takeIf { it.isNotBlank() && it != "null" },
            patchLocalPath = patchLocalPath
        )
    }

    override suspend fun restartRemoteActivity(
        config: DaemonPairingConfig,
        deviceSerial: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("project", config.remoteProjectRelPath)
            put("deviceSerial", deviceSerial)
        }
        val resObj = runCatching {
            callDaemonJson(
                config = config,
                method = "POST",
                path = "/api/restart-activity",
                safAction = "restart_activity",
                payload = body,
                timeoutMs = 15_000
            ).first
        }.getOrElse { err ->
            return@withContext false to "Redémarrage distant indisponible (${err.message})."
        }
        resObj.optBoolean("success", false) to resObj.optString("message", "Activité redémarrée")
    }

    override suspend fun requestAiFix(
        config: DaemonPairingConfig,
        filePath: String,
        code: String,
        diagnostics: List<BuildDiagnostic>,
        buildLog: String
    ): AiFixResult = withContext(Dispatchers.IO) {
        val diagArr = JSONArray()
        for (d in diagnostics) {
            diagArr.put(
                JSONObject().apply {
                    put("severity", d.severity.name)
                    put("file", d.file)
                    put("line", d.line)
                    put("column", d.column)
                    put("message", d.message)
                }
            )
        }
        val body = JSONObject().apply {
            put("project", config.remoteProjectRelPath)
            put("filePath", filePath)
            put("code", code)
            put("diagnostics", diagArr)
            put("buildLog", buildLog)
        }
        val resObj = runCatching {
            callDaemonJson(
                config = config,
                method = "POST",
                path = "/api/ai-fix",
                safAction = "ai_fix",
                payload = body,
                timeoutMs = 125_000
            ).first
        }.getOrElse { err ->
            return@withContext AiFixResult(
                success = false,
                provider = "daemon-offline",
                fixedCode = null,
                message = "Démon injoignable (${err.message})."
            )
        }
        AiFixResult(
            success = resObj.optBoolean("success", false),
            provider = resObj.optString("provider", "gemini-cli"),
            fixedCode = resObj.optString("fixedCode").takeIf { it.isNotBlank() && it != "null" },
            message = resObj.optString("message", "Correction Gemini terminée"),
            installCommand = resObj.optString("installCommand").takeIf { it.isNotBlank() && it != "null" }
        )
    }

    override suspend fun requestAiPrompt(
        config: DaemonPairingConfig,
        prompt: String,
        activeFilePath: String,
        activeCode: String
    ): AiPromptResult = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("project", config.remoteProjectRelPath)
            put("prompt", prompt)
            put("activeFilePath", activeFilePath)
            put("activeCode", activeCode)
        }
        val resObj = runCatching {
            callDaemonJson(
                config = config,
                method = "POST",
                path = "/api/ai-prompt",
                safAction = "ai_prompt",
                payload = body,
                timeoutMs = 125_000
            ).first
        }.getOrElse { err ->
            return@withContext AiPromptResult(
                success = false,
                provider = "daemon-offline",
                message = "Démon injoignable (${err.message})."
            )
        }
        val modsArr = resObj.optJSONArray("modifiedFiles")
        val mods = mutableListOf<String>()
        if (modsArr != null) {
            for (i in 0 until modsArr.length()) {
                val p = modsArr.optString(i)
                if (p.isNotBlank()) mods.add(p)
            }
        }
        AiPromptResult(
            success = resObj.optBoolean("success", false),
            provider = resObj.optString("provider", "antigravity-cli"),
            message = resObj.optString("message", "Invite Antigravity terminée."),
            modifiedFiles = mods,
            updatedActiveCode = resObj.optString("updatedActiveCode").takeIf { it.isNotBlank() && it != "null" },
            responseText = resObj.optString("responseText", "")
        )
    }

    override suspend fun pushToGitHub(
        config: DaemonPairingConfig,
        repoUrl: String,
        branch: String,
        commitMessage: String,
        githubToken: String,
        createNewRepo: Boolean,
        newRepoName: String,
        ownerLogin: String,
        isPrivate: Boolean,
        dirtyFiles: Map<String, String>
    ): GitHubSyncResult = withContext(Dispatchers.IO) {
        val dirtyObj = JSONObject()
        for ((k, v) in dirtyFiles) {
            dirtyObj.put(k, v)
        }
        val body = JSONObject().apply {
            put("project", config.remoteProjectRelPath)
            put("repoUrl", repoUrl)
            put("branch", branch)
            put("commitMessage", commitMessage)
            put("githubToken", githubToken)
            put("createNewRepo", createNewRepo)
            put("newRepoName", newRepoName)
            put("ownerLogin", ownerLogin)
            put("isPrivate", isPrivate)
            put("dirtyFiles", dirtyObj)
        }
        val resObj = runCatching {
            callDaemonJson(
                config = config,
                method = "POST",
                path = "/api/github/push",
                safAction = "github_push",
                payload = body,
                timeoutMs = 110_000
            ).first
        }.getOrElse { err ->
            return@withContext GitHubSyncResult(
                success = false,
                repoUrl = repoUrl,
                branch = branch,
                message = "Démon injoignable (${err.message})."
            )
        }
        val diagArr = resObj.optJSONArray("diagnostics")
        val parsedDiags = mutableListOf<BuildDiagnostic>()
        if (diagArr != null) {
            for (i in 0 until diagArr.length()) {
                val d = diagArr.optJSONObject(i) ?: continue
                parsedDiags.add(
                    BuildDiagnostic(
                        severity = when (d.optString("severity", "ERROR").uppercase()) {
                            "WARNING" -> BuildSeverity.WARNING
                            "INFO" -> BuildSeverity.INFO
                            else -> BuildSeverity.ERROR
                        },
                        file = d.optString("file", "git/github"),
                        line = d.optInt("line", 1),
                        column = d.optInt("column", 1),
                        message = d.optString("message", "")
                    )
                )
            }
        }
        GitHubSyncResult(
            success = resObj.optBoolean("success", false),
            repoUrl = resObj.optString("repoUrl", repoUrl),
            branch = resObj.optString("branch", branch),
            durationMs = resObj.optLong("durationMs", 0L),
            message = resObj.optString("message", "Opération GitHub terminée."),
            log = resObj.optString("log", ""),
            diagnostics = parsedDiags
        )
    }

    private class DaemonHttpStatusException(val code: Int, message: String) : Exception(message)

    /**
     * Unified zero-TLS transport:
     * 1. Tries plain local HTTP on `127.0.0.1:8443` and `localhost:8443` (no TLS, no tokens).
     * 2. Falls back to the SAF `.smallstudio-bridge` shared-folder queue if available.
     */
    private suspend fun callDaemonJson(
        config: DaemonPairingConfig,
        method: String,
        path: String,
        safAction: String,
        payload: JSONObject,
        timeoutMs: Int
    ): Pair<JSONObject, String?> {
        val bodyStr = if (method == "GET") null else payload.toString()
        val errors = mutableListOf<String>()

        for (baseUrl in candidateLocalBaseUrls(config)) {
            val attempt = runCatching {
                executeLocalHttpJson(
                    baseUrl = baseUrl,
                    method = method,
                    path = path,
                    body = bodyStr,
                    timeoutMs = timeoutMs
                )
            }
            if (attempt.isSuccess) {
                return attempt.getOrThrow() to baseUrl
            }
            val ex = attempt.exceptionOrNull()
            if (ex is DaemonHttpStatusException) {
                // The daemon IS connected and responded; surface the real error directly.
                throw ex
            }
            ex?.message?.let { errors.add("$baseUrl: $it") }
        }

        val treeUri = safBridgeUriProvider()
        if (!treeUri.isNullOrBlank()) {
            val safAttempt = runCatching {
                val safPayload = JSONObject(payload.toString()).apply {
                    put("action", safAction)
                }
                val wrapper = dispatchViaSafQueue(treeUri, safPayload, timeoutMs = timeoutMs.toLong())
                wrapper.getJSONObject("data")
            }
            if (safAttempt.isSuccess) {
                return safAttempt.getOrThrow() to null
            }
            safAttempt.exceptionOrNull()?.message?.let { errors.add("SAF: $it") }
        }

        throw IllegalStateException(
            errors.firstOrNull() ?: "Démon Linux VM non démarré"
        )
    }

    private fun executeLocalHttpJson(
        baseUrl: String,
        method: String,
        path: String,
        body: String?,
        timeoutMs: Int
    ): JSONObject {
        val endpoint = URL(baseUrl.trimEnd('/') + path)
        val conn = (endpoint.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 2_500
            readTimeout = timeoutMs
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { out ->
                    out.write(body.toByteArray(Charsets.UTF_8))
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val parsedErr = runCatching { JSONObject(text).optString("error") }.getOrNull()
                throw DaemonHttpStatusException(code, parsedErr?.takeIf { it.isNotBlank() } ?: "HTTP $code: $text")
            }
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadHotReloadPatchFromLocalHttp(
        baseUrl: String,
        projectRelPath: String,
        patchJson: JSONObject
    ): String? {
        val fileName = patchJson.optString("fileName").ifBlank { "hotreload-patch.zip" }
        val patchCacheDir = File(context.cacheDir, "apks").apply { mkdirs() }
        val localDest = File(patchCacheDir, fileName)
        val ok = runCatching {
            val encodedProj = URLEncoder.encode(projectRelPath, "UTF-8")
            val patchUrl = URL("${baseUrl.trimEnd('/')}/api/hot-reload-patch?project=$encodedProj")
            val conn = (patchUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 20_000
            }
            try {
                if (conn.responseCode == 200) {
                    conn.inputStream.use { input ->
                        localDest.outputStream().use { out -> input.copyTo(out) }
                    }
                    true
                } else {
                    false
                }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)
        return if (ok && localDest.exists()) localDest.absolutePath else null
    }

    private fun downloadApkFromLocalHttp(
        baseUrl: String,
        projectRelPath: String,
        apkJson: JSONObject
    ): CompiledApkArtifact {
        val fileName = apkJson.optString("fileName").ifBlank { "app-debug.apk" }
        val apkCacheDir = File(context.cacheDir, "apks").apply { mkdirs() }
        val localDest = File(apkCacheDir, fileName)

        runCatching {
            val encodedProj = URLEncoder.encode(projectRelPath, "UTF-8")
            val apkUrl = URL("${baseUrl.trimEnd('/')}/api/apk?project=$encodedProj")
            val conn = (apkUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 30_000
            }
            try {
                if (conn.responseCode == 200) {
                    conn.inputStream.use { input ->
                        localDest.outputStream().use { out -> input.copyTo(out) }
                    }
                }
            } finally {
                conn.disconnect()
            }
        }

        return CompiledApkArtifact(
            fileName = fileName,
            localPath = if (localDest.exists()) localDest.absolutePath else apkJson.optString("hostPath"),
            sizeBytes = apkJson.optLong("sizeBytes", localDest.length()),
            sha256 = apkJson.optString("sha256"),
            builtAtEpochMs = apkJson.optLong("updatedAtEpochMs", System.currentTimeMillis())
        )
    }

    private fun parseDevicesArray(arr: JSONArray?): List<ConnectedPhysicalDevice> {
        if (arr == null) return emptyList()
        val list = mutableListOf<ConnectedPhysicalDevice>()
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            val serial = item.optString("serial")
            if (serial.isBlank()) continue
            val transport = runCatching {
                DeviceTransportType.valueOf(item.optString("transport", "USB"))
            }.getOrDefault(if (serial.contains(':')) DeviceTransportType.WIFI else DeviceTransportType.USB)
            list.add(
                ConnectedPhysicalDevice(
                    serial = serial,
                    model = item.optString("model", serial),
                    state = item.optString("state", "device"),
                    transport = transport
                )
            )
        }
        return list
    }

    private fun parseBuildResponse(
        projectLabel: String,
        taskName: String,
        res: JSONObject,
        apkArtifact: CompiledApkArtifact?
    ): BuildRunRecord {
        val logText = res.optString("log", "")
        val diagnostics = mutableListOf<BuildDiagnostic>()
        val diagArr = res.optJSONArray("diagnostics")
        if (diagArr != null && diagArr.length() > 0) {
            for (i in 0 until diagArr.length()) {
                val d = diagArr.getJSONObject(i)
                val sev = if (d.optString("severity") == "ERROR") BuildSeverity.ERROR else BuildSeverity.WARNING
                diagnostics.add(
                    BuildDiagnostic(
                        severity = sev,
                        file = d.optString("file"),
                        line = d.optInt("line", 1),
                        column = d.optInt("column", 1),
                        message = d.optString("message")
                    )
                )
            }
        } else {
            diagnostics.addAll(GradleLogParser.parseDiagnostics(logText))
        }

        return BuildRunRecord(
            projectName = projectLabel,
            taskName = taskName,
            success = res.optBoolean("success", false),
            durationMs = res.optLong("durationMs", 0L),
            timestampMs = System.currentTimeMillis(),
            logOutput = logText,
            diagnostics = diagnostics,
            apk = apkArtifact
        )
    }

    private suspend fun dispatchViaSafQueue(
        treeUriStr: String,
        payload: JSONObject,
        timeoutMs: Long = 10_000L
    ): JSONObject {
        val treeUri = Uri.parse(treeUriStr)
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IllegalStateException("Dossier SAF inaccessible")
        val bridgeDir = rootDoc.findFile(".smallstudio-bridge")
            ?: rootDoc.createDirectory(".smallstudio-bridge")
            ?: throw IllegalStateException("Impossible de créer .smallstudio-bridge")
        val reqDir = bridgeDir.findFile("requests") ?: bridgeDir.createDirectory("requests")
            ?: throw IllegalStateException("Impossible d'ouvrir .smallstudio-bridge/requests")
        val respDir = bridgeDir.findFile("responses") ?: bridgeDir.createDirectory("responses")
            ?: throw IllegalStateException("Impossible d'ouvrir .smallstudio-bridge/responses")

        val reqId = "req-${UUID.randomUUID()}"
        payload.put("id", reqId)
        val reqDoc = reqDir.createFile("application/json", "$reqId.json")
            ?: throw IllegalStateException("Création de la requête SAF impossible")
        context.contentResolver.openOutputStream(reqDoc.uri, "wt")?.use { out ->
            out.write(payload.toString().toByteArray(Charsets.UTF_8))
            out.flush()
        }

        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val respDoc = respDir.findFile("$reqId.json")
            if (respDoc != null && respDoc.exists()) {
                val content = context.contentResolver.openInputStream(respDoc.uri)
                    ?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }
                    .orEmpty()
                respDoc.delete()
                if (content.isNotBlank()) {
                    val parsed = JSONObject(content)
                    if (!parsed.optBoolean("ok", false)) {
                        throw IllegalStateException(parsed.optString("error", "Erreur démon"))
                    }
                    return parsed
                }
            }
            delay(350)
        }
        reqDoc.delete()
        throw IllegalStateException("Délai d'attente dépassé vers le démon Linux VM")
    }

    private fun copySafStagedApkToCache(
        treeUriStr: String,
        apkJson: JSONObject
    ): CompiledApkArtifact {
        val fileName = apkJson.optString("fileName").ifBlank { "app-debug.apk" }
        val rootDoc = DocumentFile.fromTreeUri(context, Uri.parse(treeUriStr))
        val bridgeDoc = rootDoc?.findFile(".smallstudio-bridge")?.findFile(fileName)
        val apkCacheDir = File(context.cacheDir, "apks").apply { mkdirs() }
        val localDest = File(apkCacheDir, fileName)
        if (bridgeDoc != null) {
            context.contentResolver.openInputStream(bridgeDoc.uri)?.use { input ->
                localDest.outputStream().use { out -> input.copyTo(out) }
            }
        }
        return CompiledApkArtifact(
            fileName = fileName,
            localPath = if (localDest.exists()) localDest.absolutePath else apkJson.optString("hostPath"),
            sizeBytes = apkJson.optLong("sizeBytes", localDest.length()),
            sha256 = apkJson.optString("sha256"),
            builtAtEpochMs = apkJson.optLong("updatedAtEpochMs", System.currentTimeMillis())
        )
    }

    private fun runLocalStaticVerification(
        projectName: String,
        taskName: String,
        files: Map<String, String>,
        transportErrorDetail: String = ""
    ): BuildRunRecord {
        val started = System.currentTimeMillis()
        val diagnostics = mutableListOf<BuildDiagnostic>()
        val logLines = mutableListOf(
            "> Vérification statique locale Kotlin / Compose ($taskName)",
            if (transportErrorDetail.isNotBlank()) {
                "> Info : Démon Linux VM injoignable ($transportErrorDetail)."
            } else {
                "> Info : Démon Linux VM non démarré — exécution de l'analyseur syntaxique embarqué."
            }
        )

        for ((path, code) in files) {
            if (!path.endsWith(".kt")) continue
            var braceDepth = 0
            var parenDepth = 0
            code.lines().forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (!trimmed.startsWith("//")) {
                    for (ch in trimmed) {
                        when (ch) {
                            '{' -> braceDepth++
                            '}' -> braceDepth--
                            '(' -> parenDepth++
                            ')' -> parenDepth--
                        }
                    }
                    if (braceDepth < 0) {
                        diagnostics.add(
                            BuildDiagnostic(
                                BuildSeverity.ERROR,
                                path,
                                idx + 1,
                                1,
                                "Accolade fermante '}' surnuméraire"
                            )
                        )
                        braceDepth = 0
                    }
                }
            }
            if (braceDepth > 0) {
                diagnostics.add(
                    BuildDiagnostic(
                        BuildSeverity.ERROR,
                        path,
                        code.lines().size,
                        1,
                        "Bloc '{' non refermé ($braceDepth manquant)"
                    )
                )
            }
            if (parenDepth != 0) {
                diagnostics.add(
                    BuildDiagnostic(
                        BuildSeverity.ERROR,
                        path,
                        code.lines().size,
                        1,
                        "Parenthèses déséquilibrées dans le fichier"
                    )
                )
            }
        }

        val hasErrors = diagnostics.any { it.severity == BuildSeverity.ERROR }
        if (hasErrors) {
            for (d in diagnostics) {
                logLines.add("e: file:///${d.file}:${d.line}:${d.column} ${d.message}")
            }
            logLines.add("VÉRIFICATION ÉCHOUÉE (${diagnostics.size} erreur(s))")
        } else {
            logLines.add("> Analyse syntaxique réussie sur ${files.count { it.key.endsWith(".kt") }} fichier(s) Kotlin.")
            logLines.add("> Pour compiler l'APK Gradle, ouvrez le Terminal Linux (le démon démarre automatiquement).")
        }

        return BuildRunRecord(
            projectName = projectName,
            taskName = taskName,
            success = !hasErrors,
            durationMs = (System.currentTimeMillis() - started).coerceAtLeast(12L),
            timestampMs = System.currentTimeMillis(),
            logOutput = logLines.joinToString("\n"),
            diagnostics = diagnostics,
            apk = null
        )
    }
}
