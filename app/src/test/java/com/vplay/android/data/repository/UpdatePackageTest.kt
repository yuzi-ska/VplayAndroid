package com.vplay.android.data.repository

import android.content.pm.PackageInfo
import android.content.pm.Signature
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class UpdatePackageTest {
    @Suppress("DEPRECATION")
    @Test
    @Config(sdk = [26])
    fun onlyTheSamePackageAndSignerWithHigherCodeAndMatchingTagPass() {
        fun info(code: Int, signer: Int = 1) = PackageInfo().apply {
            packageName = "com.example.client"
            versionName = "1.1.0"
            versionCode = code
            signatures = arrayOf(Signature(byteArrayOf(signer.toByte())))
        }
        val installed = info(10)
        fun accepts(candidate: PackageInfo) = matchesUpdatePackage(installed, candidate, "1.1.0")
        assertTrue(accepts(info(11)))
        assertFalse(accepts(info(10)))
        assertFalse(accepts(info(9)))
        assertFalse(accepts(info(11, 2)))
        assertFalse(accepts(info(11).apply { signatures = null }))
        assertFalse(accepts(info(11).apply { packageName = "com.example.other" }))
        assertFalse(accepts(info(11).apply { versionName = "1.1.1" }))
    }
}
