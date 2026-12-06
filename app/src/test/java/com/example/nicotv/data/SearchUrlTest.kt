package com.example.nicotv.data

import com.example.nicotv.data.model.SearchQuery
import com.example.nicotv.data.remote.NicoEndpoints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchUrlTest {
    @Test fun keywordSearchUsesKeywordParam() {
        val u = NicoEndpoints.searchUrl(SearchQuery.Keyword("初音ミク"), "hot", "none", 2, 32)
        assertEquals("初音ミク", u.queryParameter("keyword"))
        assertNull(u.queryParameter("tag"))
        assertEquals("2", u.queryParameter("page"))
        assertEquals("32", u.queryParameter("pageSize"))
        assertEquals("hot", u.queryParameter("sortKey"))
        assertEquals("none", u.queryParameter("sortOrder"))
    }

    @Test fun tagSearchUsesTagParamAndKeepsOddCharacters() {
        for (tag in listOf("VOCALOID", "歌ってみた", "A/B?C#D E&F=G", "50%")) {
            val u = NicoEndpoints.searchUrl(SearchQuery.Tag(tag), "viewCount", "desc", 1, 32)
            assertEquals(tag, u.queryParameter("tag"))
            assertNull(u.queryParameter("keyword"))
            assertEquals("viewCount", u.queryParameter("sortKey"))
            assertEquals("/v2/search/video", u.encodedPath)
        }
    }
}
