package com.droid.smallstudio.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File

data class LocalDeployOutcome(
    val started: Boolean,
    val launched: Boolean = false,
    val packageId: String? = null,
    val message: String
)

interface LocalGoogleBookDeployer {
    fun installAndLaunchApk(
        apkFile: File,
        targetPackageId: String?,
        onStatusUpdate: (String) -> Unit
    ): LocalDeployOutcome

    fun restartInstalledActivity(targetPackageId: String?): LocalDeployOutcome

    fun isPackageInstalled(targetPackageId: String?): Boolean = false

    fun injectCodePatchLocally(
        patchFile: File,
        targetPackageId: String?,
        reloadSequence: Int
    ): LocalDeployOutcome = LocalDeployOutcome(
        started = false,
        packageId = targetPackageId,
        message = "Injection locale non supportée"
    )
}

class AndroidPackageInstallerDeployer(
    private val context: Context
) : LocalGoogleBookDeployer {

    override fun installAndLaunchApk(
        apkFile: File,
        targetPackageId: String?,
        onStatusUpdate: (String) -> Unit
    ): LocalDeployOutcome {
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            return LocalDeployOutcome(
                started = false,
                packageId = targetPackageId,
                message = "APK local introuvable pour déploiement sur GoogleBook (${apkFile.name})."
            )
        }

        return runCatching {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL
            ).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                if (!targetPackageId.isNullOrBlank()) {
                    setAppPackageName(targetPackageId)
                }
            }

            val sessionId = installer.createSession(params)
            val action = "com.droid.smallstudio.INSTALL_COMMIT_$sessionId"

            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent == null) return
                    val status = intent.getIntExtra(
                        PackageInstaller.EXTRA_STATUS,
                        PackageInstaller.STATUS_FAILURE
                    )
                    when (status) {
                        PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                            @Suppress("DEPRECATION")
                            val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                            } else {
                                intent.getParcelableExtra(Intent.EXTRA_INTENT)
                            }
                            if (confirmIntent != null) {
                                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                runCatching { context.startActivity(confirmIntent) }
                                onStatusUpdate("Confirmation d'installation requise sur GoogleBook...")
                            }
                        }
                        PackageInstaller.STATUS_SUCCESS -> {
                            runCatching { context.unregisterReceiver(this) }
                            val installedPkg = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
                                ?.takeIf { it.isNotBlank() }
                                ?: targetPackageId
                            val launched = launchPackageInternal(installedPkg)
                            val msg = if (launched) {
                                "Application déployée et lancée sur GoogleBook ($installedPkg)."
                            } else {
                                "Application installée sur GoogleBook ($installedPkg)."
                            }
                            onStatusUpdate(msg)
                        }
                        else -> {
                            runCatching { context.unregisterReceiver(this) }
                            val errMsg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                                ?.takeIf { it.isNotBlank() }
                                ?: "Code statut $status"
                            onStatusUpdate("Déploiement GoogleBook : $errMsg")
                        }
                    }
                }
            }

            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(action),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )

            val session = installer.openSession(sessionId)
            session.openWrite("base.apk", 0, apkFile.length()).use { out ->
                apkFile.inputStream().use { input -> input.copyTo(out) }
                session.fsync(out)
            }

            val callbackIntent = Intent(action).setPackage(context.packageName)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(context, sessionId, callbackIntent, flags)
            session.commit(pending.intentSender)
            session.close()

            LocalDeployOutcome(
                started = true,
                packageId = targetPackageId,
                message = "Déploiement sur GoogleBook lancé (${apkFile.name})..."
            )
        }.getOrElse { err ->
            LocalDeployOutcome(
                started = false,
                packageId = targetPackageId,
                message = "Déploiement GoogleBook impossible : ${err.message}"
            )
        }
    }

    override fun restartInstalledActivity(targetPackageId: String?): LocalDeployOutcome {
        if (targetPackageId.isNullOrBlank()) {
            return LocalDeployOutcome(
                started = false,
                message = "applicationId introuvable dans build.gradle.kts pour redémarrer sur GoogleBook."
            )
        }
        val launched = launchPackageInternal(targetPackageId)
        return if (launched) {
            LocalDeployOutcome(
                started = true,
                launched = true,
                packageId = targetPackageId,
                message = "Activité redémarrée sur GoogleBook ($targetPackageId)."
            )
        } else {
            LocalDeployOutcome(
                started = false,
                packageId = targetPackageId,
                message = "Application $targetPackageId non installée sur GoogleBook."
            )
        }
    }

    override fun isPackageInstalled(targetPackageId: String?): Boolean {
        if (targetPackageId.isNullOrBlank()) return false
        return runCatching {
            context.packageManager.getPackageInfo(targetPackageId, 0)
            true
        }.getOrDefault(false)
    }

    override fun injectCodePatchLocally(
        patchFile: File,
        targetPackageId: String?,
        reloadSequence: Int
    ): LocalDeployOutcome {
        if (targetPackageId.isNullOrBlank()) {
            return LocalDeployOutcome(
                started = false,
                message = "applicationId introuvable pour l'injection de code sur GoogleBook."
            )
        }
        val isInstalled = runCatching {
            context.packageManager.getPackageInfo(targetPackageId, 0)
            true
        }.getOrDefault(false)
        if (!isInstalled) {
            return LocalDeployOutcome(
                started = false,
                packageId = targetPackageId,
                message = "Application $targetPackageId pas encore installée sur GoogleBook — utilisez d'abord Déployer APK."
            )
        }
        if (!patchFile.isFile || patchFile.length() <= 0L) {
            return LocalDeployOutcome(
                started = false,
                packageId = targetPackageId,
                message = "Patch DEX introuvable (${patchFile.name})."
            )
        }
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                patchFile
            )
            context.grantUriPermission(
                targetPackageId,
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            val injectIntent = Intent("com.droid.smallstudio.ACTION_INJECT_CODE").apply {
                setPackage(targetPackageId)
                putExtra("patch_uri", uri.toString())
                putExtra("seq", reloadSequence)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.sendBroadcast(injectIntent)

            // Bring running app to foreground without killing or reinstalling it
            val resumeIntent = context.packageManager.getLaunchIntentForPackage(targetPackageId)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            }
            if (resumeIntent != null) {
                runCatching { context.startActivity(resumeIntent) }
            }

            val kb = (patchFile.length() / 1024L).coerceAtLeast(1L)
            LocalDeployOutcome(
                started = true,
                launched = true,
                packageId = targetPackageId,
                message = "Code injecté (#$reloadSequence · $kb Ko · sans réinstallation) dans $targetPackageId sur GoogleBook."
            )
        }.getOrElse { err ->
            LocalDeployOutcome(
                started = false,
                packageId = targetPackageId,
                message = "Injection de code GoogleBook impossible : ${err.message}"
            )
        }
    }

    private fun launchPackageInternal(packageId: String?): Boolean {
        if (packageId.isNullOrBlank()) return false
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageId) ?: return false
        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        )
        return runCatching {
            context.startActivity(launchIntent)
            true
        }.getOrDefault(false)
    }
}
