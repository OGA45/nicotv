package com.example.nicotv.data

import com.example.nicotv.data.auth.CookieStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExtractUserSessionTest {
    private val v = "user_session_12345_abcdef0123456789"

    @Test fun bareValue() = assertEquals(v, CookieStore.extractUserSession(v))

    @Test fun cookieString() =
        assertEquals(v, CookieStore.extractUserSession("a=b; user_session=$v; other=1"))

    @Test fun cookieHeaderPrefixAndQuotes() =
        assertEquals(v, CookieStore.extractUserSession("Cookie: user_session=\"$v\"; x=1"))

    @Test fun devToolsNewlineCopy() {
        val r = CookieStore.extractUserSession("user_session\n$v")
        assert(r == null || r == v)
    }

    @Test fun fullWidthIsNull() =
        assertNull(CookieStore.extractUserSession("ｕｓｅｒ＿ｓｅｓｓｉｏｎ＝ａｂｃｄｅｆｇｈｉｊ"))

    @Test fun garbageIsNull() {
        assertNull(CookieStore.extractUserSession("abc"))
        assertNull(CookieStore.extractUserSession("foo=bar; baz=1"))
        assertNull(CookieStore.extractUserSession("abc\ndef"))
        assertNull(CookieStore.extractUserSession(""))
    }
}
