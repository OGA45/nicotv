package com.example.nicotv.data

import com.example.nicotv.data.model.OwnerType
import com.example.nicotv.data.remote.ChannelPageParser
import com.example.nicotv.data.remote.dto.MeResponse
import com.example.nicotv.data.remote.dto.NicoJson
import com.example.nicotv.data.remote.dto.UserVideosResponse
import com.example.nicotv.data.remote.dto.WatchResponse
import com.example.nicotv.data.remote.dto.toUploaderProfile
import com.example.nicotv.data.remote.dto.toSummary
import com.example.nicotv.data.remote.dto.toWatchData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UploaderParsingTest {

    @Test
    fun channelPageHtml() {
        val html = javaClass.getResource("/channel_video_page.html")!!.readText()
        val r = ChannelPageParser.parse(html, "ch2650288")
        assertEquals(OwnerType.Channel, r.profile.type)
        assertEquals("薬屋のひとりごと 第3期", r.profile.name)
        assertEquals(10, r.profile.videoCount)
        assertTrue(r.profile.iconUrl!!.startsWith("https://"))
        assertFalse(r.profile.description.contains("&"))
        assertEquals(3, r.items.size)
        val v = r.items.first()
        assertEquals("so47117206", v.id)
        assertEquals("薬屋のひとりごと 第3期 第58話「西都」", v.title)
        assertEquals(1440, v.durationSec)
        assertEquals(20086L, v.viewCount)
        assertEquals(3534L, v.commentCount)
        assertEquals(86L, v.mylistCount)
        assertEquals("2026/12/05", v.registeredDateText)
        assertEquals("ch2650288", v.ownerId)
        assertFalse(v.isPaymentRequired)
        assertTrue(v.thumbnailUrl!!.startsWith("https://nicovideo.cdn.nimg.jp/thumbnails/"))
        assertTrue(r.items[1].isPaymentRequired)
    }

    @Test
    fun channelPageWithoutList() {
        val r = ChannelPageParser.parse("<html></html>", "ch1")
        assertTrue(r.items.isEmpty())
        assertEquals("ch1", r.profile.name)
        assertNull(r.profile.videoCount)
    }

    @Test
    fun unescape() {
        assertEquals("a & b < c \"d\" 'e' ★", ChannelPageParser.unescape("a &amp; b &lt; c &quot;d&quot; &#39;e&#39; &#x2605;"))
    }

    @Test
    fun userProfile() {
        val json = """{"meta":{"status":200},"data":{"user":{"id":1594318,"nickname":"moco78",
            "icons":{"small":"s","large":"l"},"description":"a<br>b","strippedDescription":"a\nb","followerCount":157478}}}"""
        val p = NicoJson.decodeFromString<MeResponse>(json).data!!.toUploaderProfile()!!
        assertEquals("1594318", p.id)
        assertEquals("moco78", p.name)
        assertEquals("l", p.iconUrl)
        assertEquals("a\nb", p.description)
        assertEquals(157478L, p.followerCount)
        // fallback when only the HTML description is present
        val p2 = NicoJson.decodeFromString<MeResponse>(
            """{"data":{"user":{"id":"5","nickname":"x","description":"a<br />b<a href=\"u\">c</a>"}}}""",
        ).data!!.toUploaderProfile()!!
        assertEquals("a\nbc", p2.description)
    }

    @Test
    fun userVideos() {
        val json = """{"meta":{"status":200},"data":{"totalCount":2883,"items":[{"series":null,"essential":
            {"id":"sm47123123","title":"t","registeredAt":"2026-12-04T23:53:07+09:00","count":{"view":1,"comment":2,"mylist":3,"like":4},
             "duration":452,"owner":{"ownerType":"user","id":"1594318","name":"moco78","iconUrl":"i"}}},{"essential":null}]}}"""
        val d = NicoJson.decodeFromString<UserVideosResponse>(json).data!!
        assertEquals(2883, d.totalCount)
        val items = d.items.mapNotNull { it.essential?.toSummary() }
        assertEquals(1, items.size)
        assertEquals("sm47123123", items[0].id)
        assertEquals("1594318", items[0].ownerId)
    }

    @Test
    fun watchOwnerIsUserOrChannel() {
        fun owner(extra: String) = NicoJson.decodeFromString<WatchResponse>(
            """{"data":{"video":{"id":"x","title":"t"},"media":{"domand":{"accessRightKey":"k"}},$extra}}""",
        ).data!!.toWatchData("x")!!.owner

        val u = owner(""""owner":{"id":123,"nickname":"nick","iconUrl":"u"},"channel":null""")!!
        assertEquals(OwnerType.User, u.type)
        assertEquals("123", u.id)
        val c = owner(""""owner":null,"channel":{"id":"ch2650288","name":"薬屋","thumbnail":{"url":"big","smallUrl":"small"}}""")!!
        assertEquals(OwnerType.Channel, c.type)
        assertEquals("ch2650288", c.id)
        assertEquals("big", c.iconUrl)
        assertNull(owner(""""owner":null,"channel":null"""))
        assertNotNull(u)
    }
}
