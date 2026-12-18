package com.vplay.android.ui.search

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchScreenTest {

    @Test
    fun isSearchQueryTooShort_usesNormalizedQueryLength() {
        assertTrue(isSearchQueryTooShort("  "))
        assertTrue(isSearchQueryTooShort("　"))
        assertFalse(isSearchQueryTooShort(" ab "))
        assertFalse(isSearchQueryTooShort("星际"))
    }
}
