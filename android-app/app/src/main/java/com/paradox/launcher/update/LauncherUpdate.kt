// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.security.MessageDigest

/** The feed offers a newer build of this launcher. */
data class LauncherOffer(
    val entry: CatalogEntry,
    /** Bytes to download (only the changed pieces when the feed knows the installed build). */
    val downloadBytes: Long,
    /** Signed with another certificate than this launcher: Android would refuse it as an update. */
    val foreignSigner: Boolean
)

/**
 * The launcher updating itself from the same signed feed as the games:
 * 1. [offer]: the feed's launcher entry has a higher versionCode than this build;
 * 2. the APK downloads with [PackUpdater], reusing the pieces of the installed APK;
 * 3. [verify] checks the file against the signed catalog and this app before
 * 4. [LauncherInstaller] hands it to Android's PackageInstaller.
 */
object LauncherUpdate {
    /** Catalog kind of the launcher's APK (`paradox feed publish-apk`). */
    const val KIND = "launcher"

    /**
     * The launcher build in [catalog] for [packageName], when its versionCode is higher than
     * [installedVersionCode]. [installedBuild] (SHA-256 of the installed APK) sizes the download;
     * [ownSigners] (this app's certificates) flags an APK Android would not install over it.
     */
    fun offer(
        catalog: Catalog,
        packageName: String,
        installedVersionCode: Long,
        installedBuild: String?,
        ownSigners: List<String>
    ): LauncherOffer? {
        val e = catalog.entries.filter { it.isLauncher && it.id == packageName }.maxByOrNull { it.versionCode } ?: return null
        if (e.versionCode <= installedVersionCode) return null
        val foreign = e.signers.isNotEmpty() && ownSigners.isNotEmpty() && e.signers.toSet() != ownSigners.toSet()
        return LauncherOffer(e, e.downloadFrom(installedBuild), foreign)
    }

    /**
     * Checks a downloaded launcher APK before it goes to the installer. Throws [FeedException]
     * when:
     * - its SHA-256 is not the one in the signed catalog;
     * - it is another app, or not newer than this one;
     * - its signer certificates differ from the running app's ([runningSigners]).
     */
    fun verify(apk: File, entry: CatalogEntry, packageName: String, installedVersionCode: Long, runningSigners: List<String>): ApkInfo {
        if (!apk.isFile || apk.length() != entry.size || FeedClient.hex(sha256(apk)) != entry.sha256) {
            throw FeedException("The downloaded launcher does not match the signed catalog")
        }
        val info = ApkFile.read(apk)
        if (info.packageName != packageName) {
            throw FeedException("The downloaded APK is another app (${info.packageName}), not this launcher")
        }
        if (info.versionCode != entry.versionCode || info.versionCode <= installedVersionCode) {
            throw FeedException("The downloaded launcher is version ${info.versionCode}, not newer than this one ($installedVersionCode)")
        }
        if (runningSigners.isEmpty() || info.signers.toSet() != runningSigners.toSet()) {
            throw FeedException("The downloaded launcher is signed with another certificate than this one; Android would refuse it")
        }
        return info
    }

    fun sha256(file: File): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest()
    }
}

/** What Android's installer said about a launcher update. */
data class InstallResult(val status: Int, val message: String?) {
    val waitingForUser: Boolean get() = status == PackageInstaller.STATUS_PENDING_USER_ACTION
    val succeeded: Boolean get() = status == PackageInstaller.STATUS_SUCCESS
}

/**
 * Installs a verified launcher APK over this app with [PackageInstaller]. Android checks the
 * signature again and replaces the app (which closes it); app data, saves and settings stay.
 */
object LauncherInstaller {
    /** The last answer from the installer; the ViewModel reads and clears it. */
    val results = MutableStateFlow<InstallResult?>(null)

    /** True when the player allowed this app to install apps ("Install unknown apps"). */
    fun allowed(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            // A self-update needs no second confirmation where Android allows it (12+).
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out, 1 shl 20) }
                    session.fsync(out)
                }
                val intent = Intent(context, InstallResultReceiver::class.java).setPackage(context.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }
}

/** Status of a launcher install session (registered in the manifest, not exported). */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // Android asks the player to confirm: show its dialog.
            val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
            confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (confirm != null) runCatching { context.startActivity(confirm) }
        }
        LauncherInstaller.results.value = InstallResult(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
}
