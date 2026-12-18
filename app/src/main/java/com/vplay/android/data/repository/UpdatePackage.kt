package com.vplay.android.data.repository

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File

@Suppress("DEPRECATION")
internal fun verifyUpdatePackage(manager: PackageManager, packageName: String, file: File, version: String): Boolean {
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    val installed = manager.getPackageInfo(packageName, flags)
    val candidate = manager.getPackageArchiveInfo(file.absolutePath, flags) ?: return false
    return matchesUpdatePackage(installed, candidate, version)
}

internal fun matchesUpdatePackage(installed: PackageInfo, candidate: PackageInfo, version: String): Boolean {
    if (candidate.packageName != installed.packageName || candidate.versionName != version) return false
    if (PackageInfoCompat.getLongVersionCode(candidate) <= PackageInfoCompat.getLongVersionCode(installed)) return false
    val current = installed.currentSigners()
    return current.isNotEmpty() && current == candidate.currentSigners()
}

@Suppress("DEPRECATION")
private fun PackageInfo.currentSigners() = if (Build.VERSION.SDK_INT >= 28) {
    signingInfo?.apkContentsSigners.orEmpty().toSet()
} else {
    signatures.orEmpty().toSet()
}
