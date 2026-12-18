package com.vplay.android.data.repository

import android.content.Context
import com.vplay.android.core.serialization.AppJson
import com.vplay.android.domain.repository.AppRelease
import com.vplay.android.domain.repository.ReleaseApk
import com.vplay.android.domain.repository.ReleaseRepository
import com.vplay.android.domain.repository.UpdateVerificationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val REPOSITORY = "yuzi-ska/VplayAndroid"
private const val MAX_RELEASE_BYTES = 512L * 1024
private const val MAX_APK_BYTES = 256L * 1024 * 1024
private val digestPattern = Regex("[0-9a-f]{64}")
private val apkName = Regex("[A-Za-z0-9][A-Za-z0-9._-]*[.]apk", RegexOption.IGNORE_CASE)
private val assetHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")

@Serializable
private data class GitHubRelease(
    @SerialName("tag_name") val tag: String,
    val body: String? = null,
    val draft: Boolean,
    val prerelease: Boolean,
    val assets: List<GitHubAsset> = emptyList(),
)

@Serializable
private data class GitHubAsset(
    val name: String,
    val size: Long,
    val state: String,
    val digest: String? = null,
)

private fun GitHubRelease.installableApk(): ReleaseApk? {
    val asset = assets.singleOrNull { it.state == "uploaded" && it.name.endsWith(".apk", ignoreCase = true) }
        ?: return null
    val digest = asset.digest?.takeIf { it.startsWith("sha256:") }?.substringAfter(':')?.lowercase() ?: return null
    if (!digestPattern.matches(digest) || !apkName.matches(asset.name) || asset.size !in 1..MAX_APK_BYTES) return null
    return ReleaseApk(asset.name, asset.size, digest)
}

class GitHubReleaseRepository internal constructor(
    base: OkHttpClient,
    private val cache: File,
    private val verifyPackage: (File, String) -> Boolean,
) : ReleaseRepository {
    constructor(base: OkHttpClient, context: Context) : this(
        base, context.cacheDir.resolve("updates"),
        { file, version -> verifyUpdatePackage(context.packageManager, context.packageName, file, version) },
    )

    private val client = base.newBuilder().followRedirects(false).build()

    override suspend fun latest(): AppRelease? {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$REPOSITORY/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Vplay-Android")
            .build()
        return execute(request, 10, ::readRelease)
    }

    private fun readRelease(response: Response): AppRelease? {
        if (response.code == 404) return null
        if (!response.isSuccessful) throw IOException("GitHub HTTP ${response.code}")
        val source = response.body.source()
        if (source.request(MAX_RELEASE_BYTES + 1)) throw IOException("Release response too large")
        val release = AppJson.decodeFromString<GitHubRelease>(source.readUtf8())
        if (release.draft || release.prerelease) return null
        if (AppRelease.components(release.tag) == null) throw IOException("Invalid release tag")
        return AppRelease(
            release.tag,
            release.body.orEmpty().trim().take(4000),
            "https://github.com/$REPOSITORY/releases/tag/${release.tag}",
            release.installableApk(),
        )
    }

    override suspend fun download(release: AppRelease, onProgress: (Int) -> Unit): File {
        val apk = release.apk ?: throw UpdateVerificationException()
        if (AppRelease.components(release.tag) == null || !apkName.matches(apk.name) ||
            apk.size !in 1..MAX_APK_BYTES || !digestPattern.matches(apk.sha256)
        ) throw UpdateVerificationException()

        // 固定仓库和标签，只用附件名构造下载入口。
        val url = "https://github.com/$REPOSITORY/releases/download/${release.tag}/${apk.name}".toHttpUrl()
        var pending: File? = null
        try {
            return withContext(Dispatchers.IO) {
                cache.mkdirs()
                cache.listFiles()?.filter { it.name.startsWith("update-") }?.forEach { it.delete() }
                val file = File.createTempFile("update-", ".apk", cache)
                pending = file
                file.outputStream().use { output ->
                    val redirect = fetch(url, apk, output, onProgress)
                    if (redirect != null && fetch(redirect, apk, output, onProgress) != null) {
                        throw IOException("Too many redirects")
                    }
                }
                ensureActive()
                if (!verifyPackage(file, release.tag.removePrefix("v"))) throw UpdateVerificationException()
                file
            }
        } catch (e: Exception) {
            pending?.delete()
            throw e
        }
    }

    private suspend fun fetch(
        url: HttpUrl,
        apk: ReleaseApk,
        output: OutputStream,
        onProgress: (Int) -> Unit,
    ): HttpUrl? {
        val request = Request.Builder().url(url).header("User-Agent", "Vplay-Android").build()
        return execute(request, 300) { response ->
            if (response.isRedirect) {
                val next = response.header("Location")?.let(url::resolve)
                if (next == null || !next.isHttps || next.port != 443 || next.host !in assetHosts ||
                    next.username.isNotEmpty() || next.password.isNotEmpty()
                ) throw UpdateVerificationException()
                return@execute next
            }
            if (response.code != 200) throw IOException("GitHub HTTP ${response.code}")
            val size = response.body.contentLength()
            if (size >= 0 && size != apk.size) throw UpdateVerificationException()
            val hash = MessageDigest.getInstance("SHA-256")
            var count = 0L
            var last = 0
            val buffer = ByteArray(64 * 1024)
            val input = response.body.byteStream()
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                count += n
                if (count > apk.size) throw UpdateVerificationException()
                output.write(buffer, 0, n)
                hash.update(buffer, 0, n)
                val percent = (count * 100 / apk.size).toInt()
                if (percent > last) {
                    last = percent
                    onProgress(percent)
                }
            }
            if (count != apk.size || hash.digest().toHexString() != apk.sha256) throw UpdateVerificationException()
            null
        }
    }

    private suspend fun <T> execute(request: Request, seconds: Long, read: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            call.timeout().timeout(seconds, TimeUnit.SECONDS)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val value = response.use {
                            if (!continuation.isActive) return
                            read(it)
                        }
                        continuation.resume(value)
                    } catch (e: Exception) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }
}
