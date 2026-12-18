/*
 * 创建时间：2026-07-19 21:00:00
 *
 * 首选字幕匹配纯函数测试。
 */

package com.vplay.android.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferredSubtitleLanguageTest {

    @Test
    fun matchesLanguage_chineseSimplifiedAliases() {
        val zhHans = PreferredSubtitleLanguage.CHINESE_SIMPLIFIED
        assertTrue(zhHans.matchesLanguage("zh"))
        assertTrue(zhHans.matchesLanguage("chi"))
        assertTrue(zhHans.matchesLanguage("zh-CN"))
        assertTrue(zhHans.matchesLanguage("zho"))
        assertTrue(zhHans.matchesLanguage("zh-Hans"))
    }

    @Test
    fun matchesLanguage_chineseScriptsDoNotCrossMatch() {
        assertFalse(PreferredSubtitleLanguage.CHINESE_SIMPLIFIED.matchesLanguage("zh-Hant"))
        assertFalse(PreferredSubtitleLanguage.CHINESE_SIMPLIFIED.matchesLanguage("zh-TW"))
        assertFalse(PreferredSubtitleLanguage.CHINESE_TRADITIONAL.matchesLanguage("zh-Hans"))
        assertFalse(PreferredSubtitleLanguage.CHINESE_TRADITIONAL.matchesLanguage("zh-CN"))
    }

    @Test
    fun labels_useEndonyms_notAllChinese() {
        assertEquals("English", PreferredSubtitleLanguage.ENGLISH.label)
        assertEquals("日本語", PreferredSubtitleLanguage.JAPANESE.label)
        assertEquals("한국어", PreferredSubtitleLanguage.KOREAN.label)
        assertEquals("Français", PreferredSubtitleLanguage.FRENCH.label)
        assertEquals("Deutsch", PreferredSubtitleLanguage.GERMAN.label)
        assertEquals("Español", PreferredSubtitleLanguage.SPANISH.label)
        assertEquals("Русский", PreferredSubtitleLanguage.RUSSIAN.label)
        assertEquals("简体中文", PreferredSubtitleLanguage.CHINESE_SIMPLIFIED.label)
        assertEquals("繁體中文", PreferredSubtitleLanguage.CHINESE_TRADITIONAL.label)
    }

    @Test
    fun entries_haveNoGenericChineseDuplicate() {
        val codes = PreferredSubtitleLanguage.entries.map { it.code }
        assertTrue("zh" !in codes)
        assertEquals(1, codes.count { it == "zh-Hans" })
        assertEquals(1, codes.count { it == "zh-Hant" })
    }

    @Test
    fun selectPreferredSubtitleIndex_picksMatchingLanguage() {
        val languages = listOf("eng", "jpn", "chi")
        // 历史 "zh" 映射到简体，仍能匹配 chi/zh 轨
        assertEquals(2, selectPreferredSubtitleIndex(languages, "zh"))
        assertEquals(2, selectPreferredSubtitleIndex(languages, "zh-Hans"))
        assertEquals(0, selectPreferredSubtitleIndex(languages, "en"))
        assertNull(selectPreferredSubtitleIndex(languages, ""))
        assertNull(selectPreferredSubtitleIndex(languages, "ko"))
    }

    @Test
    fun selectPreferredSubtitleIndex_keepsChineseScriptsSeparate() {
        val languages = listOf("zh-CN", "zh-TW")

        assertEquals(0, selectPreferredSubtitleIndex(languages, "zh-Hans"))
        assertEquals(1, selectPreferredSubtitleIndex(languages, "zh-Hant"))
    }

    @Test
    fun fromCode_legacyChineseMapsToSimplified() {
        assertEquals(PreferredSubtitleLanguage.CHINESE_SIMPLIFIED, PreferredSubtitleLanguage.fromCode("zh"))
        assertEquals(PreferredSubtitleLanguage.CHINESE_SIMPLIFIED, PreferredSubtitleLanguage.fromCode("zh-Hans"))
        assertEquals(PreferredSubtitleLanguage.CHINESE_TRADITIONAL, PreferredSubtitleLanguage.fromCode("zh-Hant"))
    }
}
