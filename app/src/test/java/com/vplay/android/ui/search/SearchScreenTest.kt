package com.vplay.android.ui.search

import com.vplay.android.domain.search.SearchTerm
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchScreenTest {

    @Test
    fun searchTerm_usesNormalizedQueryLength() {
        assertTrue(SearchTerm("  ").tooShort)
        assertTrue(SearchTerm("　").tooShort)
        assertFalse(SearchTerm(" ab ").tooShort)
        assertFalse(SearchTerm("星际").tooShort)
    }
}
