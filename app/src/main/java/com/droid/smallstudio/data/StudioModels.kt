package com.droid.smallstudio.data

import kotlinx.serialization.Serializable

@Serializable
data class ProjectFileEntry(
    val relativePath: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long = 0L
) {
    val fileName: String get() = relativePath.substringAfterLast('/')
    val parentFolder: String get() = relativePath.substringBeforeLast('/', "")
}

@Serializable
data class WorkspaceProject(
    val id: String,
    val name: String,
    val rootDirPath: String,
    val safTreeUri: String? = null,
    val isComposeMultiplatform: Boolean = false
)

@Serializable
enum class BuildSeverity {
    ERROR,
    WARNING,
    INFO
}

@Serializable
data class BuildDiagnostic(
    val severity: BuildSeverity,
    val file: String,
    val line: Int,
    val column: Int,
    val message: String
)

@Serializable
data class CompiledApkArtifact(
    val fileName: String,
    val localPath: String,
    val sizeBytes: Long,
    val sha256: String,
    val builtAtEpochMs: Long
)

@Serializable
data class BuildRunRecord(
    val id: Long = 0L,
    val projectName: String,
    val taskName: String,
    val success: Boolean,
    val durationMs: Long,
    val timestampMs: Long,
    val logOutput: String,
    val diagnostics: List<BuildDiagnostic> = emptyList(),
    val apk: CompiledApkArtifact? = null
)

@Serializable
data class DaemonPairingConfig(
    val url: String = "http://127.0.0.1:8443",
    val certSha256: String = "",
    val authToken: String = "smallstudio-local",
    val remoteProjectRelPath: String = "."
)

data class DaemonStatus(
    val connected: Boolean,
    val transportLabel: String,
    val vmArch: String = "",
    val lowMemoryGuard: Boolean = false,
    val detailMessage: String = ""
)

@Serializable
enum class PaletteDockPosition {
    START,
    TOP,
    END
}

@Serializable
enum class ExplorerViewMode {
    LIST,
    GRID
}

@Serializable
data class WorkspaceSnapshot(
    val exportedAtEpochMs: Long,
    val projectName: String,
    val isComposeMultiplatform: Boolean,
    val openTabs: List<String>,
    val activeFile: String?,
    val files: Map<String, String>
)

@Serializable
enum class DeviceTransportType {
    USB,
    WIFI
}

@Serializable
enum class DeployTargetMode(val shortLabel: String, val fullLabel: String) {
    GOOGLEBOOK_ONLY("GoogleBook", "GoogleBook uniquement"),
    PHYSICAL_DEVICE_ONLY("USB / Wi-Fi", "Appareil Android (USB / Wi-Fi)"),
    BOTH("Tous", "GoogleBook + USB / Wi-Fi")
}

@Serializable
data class ConnectedPhysicalDevice(
    val serial: String,
    val model: String,
    val state: String,
    val transport: DeviceTransportType
) {
    val isOnline: Boolean get() = state == "device"
}

@Serializable
data class HotReloadResult(
    val success: Boolean,
    val deviceSerial: String,
    val transport: DeviceTransportType,
    val durationMs: Long,
    val reloadSequence: Int = 1,
    val message: String,
    val diagnostics: List<BuildDiagnostic> = emptyList(),
    val apk: CompiledApkArtifact? = null,
    val injectionMode: String = "CODE_INJECTION",
    val injectedBytes: Long = 0L,
    val targetPackageId: String? = null,
    val patchLocalPath: String? = null
)

data class AiFixResult(
    val success: Boolean,
    val provider: String,
    val fixedCode: String?,
    val message: String,
    val installCommand: String? = null
)

data class AiPromptResult(
    val success: Boolean,
    val provider: String,
    val message: String,
    val modifiedFiles: List<String> = emptyList(),
    val updatedActiveCode: String? = null,
    val responseText: String = ""
)

data class GitHubSyncResult(
    val success: Boolean,
    val repoUrl: String,
    val branch: String = "main",
    val durationMs: Long = 0L,
    val message: String = "",
    val log: String = "",
    val diagnostics: List<BuildDiagnostic> = emptyList()
)

object DaemonCommandBuilder {
    private const val START_SCRIPT =
        "/mnt/shared/Documents/EchoProtocol/SmallAndroidStudio/daemon/start_daemon.sh"
    private const val DEFAULT_WORKSPACE = "/mnt/shared/Documents/EchoProtocol"

    fun resolveProjectVmFolder(project: WorkspaceProject?): String {
        val safUri = project?.safTreeUri
        if (!safUri.isNullOrBlank()) {
            val decoded = runCatching { java.net.URLDecoder.decode(safUri, "UTF-8") }.getOrDefault(safUri)
            val treePart = decoded.substringAfter("/tree/", "")
                .substringBefore("/document/")
            if (treePart.startsWith("primary:")) {
                val rel = treePart.removePrefix("primary:").trim('/')
                return if (rel.isEmpty()) "/mnt/shared" else "/mnt/shared/$rel"
            }
        }
        val rootPath = project?.rootDirPath.orEmpty()
        if (rootPath.startsWith("/mnt/shared/")) {
            return rootPath
        }
        if (rootPath.startsWith("/storage/emulated/10/")) {
            return "/mnt/shared/" + rootPath.removePrefix("/storage/emulated/10/")
        }
        return DEFAULT_WORKSPACE
    }

    fun buildLaunchCommand(project: WorkspaceProject?): String {
        val folder = resolveProjectVmFolder(project)
        return "cd \"$folder\" && $START_SCRIPT \"$folder\""
    }
}
