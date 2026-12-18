package com.vplay.android.data.repository

import com.vplay.android.core.network.OkHttpFactory
import com.vplay.android.domain.repository.AppRelease
import com.vplay.android.domain.repository.ReleaseApk
import com.vplay.android.domain.repository.UpdateVerificationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class GitHubReleaseRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private val payload = "signed application fixture"
    private val checksum = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray()).toHexString()
    private val asset = """{"name":"vplay.apk","size":${payload.length},"digest":"sha256:$checksum","state":"uploaded","browser_download_url":"https://example.com/untrusted"}"""
    private val release = AppRelease(
        "v1.1.0", "新版说明", "", ReleaseApk("vplay.apk", payload.length.toLong(), checksum),
    )

    private fun MockWebServer.client(urls: MutableList<String> = mutableListOf()) =
        OkHttpFactory.create().newBuilder().addInterceptor { chain ->
            val request = chain.request()
            urls.add(request.url.toString())
            chain.proceed(request.newBuilder().url(url(request.url.encodedPath)).build())
        }.build()

    @Test
    fun downloadsOnlyAfterConfirmationAndChecksTheDigestBeforePackageInspection() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val urls = mutableListOf<String>()
            val repo = GitHubReleaseRepository(server.client(urls), folder.root) { apk, version ->
                apk.readText() == payload && version == "1.1.0"
            }
            server.enqueue(MockResponse().setBody(
                """{"tag_name":"v1.1.0","draft":false,"prerelease":false,"assets":[$asset,{"state":"uploaded","size":3,"name":"source.zip"}]}""",
            ))
            val update = checkNotNull(repo.latest())
            assertEquals(release.apk, update.apk)
            assertEquals(1, server.requestCount)
            val redirected = "https://release-assets.githubusercontent.com/downloads/file"
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", redirected))
            server.enqueue(MockResponse().setBody(payload))
            val progress = mutableListOf<Int>()
            val file = repo.download(update) { progress.add(it) }
            assertEquals(payload, file.readText())
            assertEquals(100, progress.last())
            assertEquals("https://github.com/yuzi-ska/VplayAndroid/releases/download/v1.1.0/vplay.apk", urls[1])
            assertEquals(redirected, urls[2])
            repeat(3) {
                val headers = server.takeRequest().headers
                for (name in listOf("Authorization", "X-Emby-Token", "X-Emby-Authorization")) assertNull(headers[name])
            }
        }
    }

    @Test
    fun missingOrAmbiguousApkDoesNotEnableDirectDownload() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val repo = GitHubReleaseRepository(server.client(), folder.root) { _, _ -> false }
            for (assets in listOf(
                "$asset,$asset", asset.replace("sha256:$checksum", "other"),
                asset.replace("vplay.apk", "../vplay.apk"), asset.replace("uploaded", "open"),
                asset.replace("\"sha256:$checksum\"", "null"), asset.replace(":${payload.length},", ":0,"),
            )) {
                server.enqueue(MockResponse().setBody(
                    """{"tag_name":"v1.1.0","draft":false,"prerelease":false,"assets":[$assets]}""",
                ))
                assertNull(checkNotNull(repo.latest()).apk)
            }
        }
    }

    @Test
    fun badRedirectWrongSizeTamperingAndInvalidPackageLeaveNoApk() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            var inspected = 0
            val repo = GitHubReleaseRepository(server.client(), folder.root) { _, _ -> inspected++; false }
            for (location in listOf("https://example.com/bad", "http://objects.githubusercontent.com/bad")) {
                server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", location))
            }
            server.enqueue(MockResponse().setBody("truncated"))
            server.enqueue(MockResponse().setChunkedBody(payload + "!", 5))
            server.enqueue(MockResponse().setBody(payload.reversed()))
            server.enqueue(MockResponse().setBody(payload))
            repeat(6) {
                val error = runCatching { repo.download(release) {} }.exceptionOrNull()
                assertTrue(error is UpdateVerificationException)
                assertTrue(folder.root.listFiles()!!.isEmpty())
            }
            assertEquals(6, server.requestCount)
            assertEquals(1, inspected)
        }
    }

    @Test
    fun cancellationDuringTransferRemovesPartialFile() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody(payload).throttleBody(2, 200, TimeUnit.MILLISECONDS))
            val repo = GitHubReleaseRepository(server.client(), folder.root) { _, _ -> error("cancelled") }
            val started = CompletableDeferred<Unit>()
            val job = launch { repo.download(release) { started.complete(Unit) } }
            withTimeout(5000) { started.await(); job.cancelAndJoin() }
            assertTrue(folder.root.listFiles()!!.isEmpty())
        }
    }

    @Test
    fun checksThePublicStableChannelAndIgnoresUntrustedLinks() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = OkHttpFactory.create().newBuilder().addInterceptor { chain ->
                val request = chain.request()
                assertEquals("https://api.github.com/repos/yuzi-ska/VplayAndroid/releases/latest", request.url.toString())
                chain.proceed(request.newBuilder().url(server.url("/")).build())
            }.build()
            val releases = GitHubReleaseRepository(client, folder.root) { _, _ -> false }
            fun enqueue(tag: String, draft: Boolean = false, preview: Boolean = false) {
                server.enqueue(MockResponse().setBody(
                    """{"tag_name":"$tag","body":"新版说明","draft":$draft,"prerelease":$preview,"html_url":"https://example.com"}""",
                ))
            }
            enqueue("v1.10.0")
            val result = checkNotNull(releases.latest())
            assertEquals("新版说明", result.notes)
            assertEquals("https://github.com/yuzi-ska/VplayAndroid/releases/tag/v1.10.0", result.pageUrl)
            val headers = server.takeRequest().headers
            for (name in listOf("Authorization", "X-Emby-Token", "X-Emby-Authorization")) assertNull(headers[name])
            assertTrue(result.isNewerThan("1.9.9"))
            assertTrue(result.isNewerThan("1.10.0-beta"))
            assertFalse(result.isNewerThan("1.10.0"))
            assertFalse(result.isNewerThan("1.10.0-debug"))
            assertFalse(result.isNewerThan("2.0.0"))
            assertTrue(AppRelease("1.0.1", "", "").isNewerThan("1.0.0"))
            enqueue("v2.0.0", draft = true)
            assertNull(releases.latest())
            enqueue("v2.0.0-beta", preview = true)
            assertNull(releases.latest())
            server.enqueue(MockResponse().setResponseCode(404))
            assertNull(releases.latest())
            enqueue("../../other")
            assertTrue(runCatching { releases.latest() }.exceptionOrNull() is IOException)
            server.enqueue(MockResponse().setResponseCode(429))
            assertTrue(runCatching { releases.latest() }.exceptionOrNull() is IOException)
            server.enqueue(MockResponse().setBody("x".repeat(524289)))
            assertTrue(runCatching { releases.latest() }.exceptionOrNull() is IOException)
        }
    }
}
