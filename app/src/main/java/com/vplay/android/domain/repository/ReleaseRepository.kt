package com.vplay.android.domain.repository

import java.io.File

interface ReleaseRepository {
    suspend fun latest(): AppRelease?
    suspend fun download(release: AppRelease, onProgress: (Int) -> Unit): File
}

data class ReleaseApk(val name: String, val size: Long, val sha256: String)

class UpdateVerificationException : Exception()

data class AppRelease(
    val tag: String,
    val notes: String,
    val pageUrl: String,
    val apk: ReleaseApk? = null,
) {
    fun isNewerThan(installed: String): Boolean {
        val remote = components(tag) ?: return false
        val local = components(installed.substringBefore('-')) ?: return false
        for (i in remote.indices) {
            if (remote[i] != local[i]) return remote[i] > local[i]
        }
        return installed.substringAfter('-', "").let { it.isNotEmpty() && it != "debug" }
    }

    companion object {
        private val stable = Regex("v?(0|[1-9][0-9]*)[.](0|[1-9][0-9]*)[.](0|[1-9][0-9]*)")

        internal fun components(tag: String): List<Int>? =
            stable.matchEntire(tag)?.groupValues?.drop(1)?.map { it.toIntOrNull() ?: return null }
    }
}
