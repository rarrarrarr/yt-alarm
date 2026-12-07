package com.ytalarm.videos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParseVideoIdTest {
    private val id = "2N0ShfOOEq4"

    private fun parses(input: String) = assertEquals(input, id, VideoRules.parseVideoId(input))

    @Test fun bareId() = parses(id)
    @Test fun bareIdWithSpaces() = parses("  $id \n")
    @Test fun idWithDashAndUnderscore() = assertEquals("a-b_c-d_e-f", VideoRules.parseVideoId("a-b_c-d_e-f"))

    @Test fun watchLink() = parses("https://www.youtube.com/watch?v=$id")
    @Test fun watchLinkMobile() = parses("https://m.youtube.com/watch?v=$id")
    @Test fun watchLinkWithMoreParams() = parses("https://www.youtube.com/watch?list=PL123&v=$id&t=42s")
    @Test fun watchLinkNoScheme() = parses("youtube.com/watch?v=$id")
    @Test fun shortLink() = parses("https://youtu.be/$id")
    @Test fun shortLinkFromShareSheet() = parses("https://youtu.be/$id?si=AbCdEfGhIjKlMnOp")
    @Test fun shorts() = parses("https://www.youtube.com/shorts/$id")
    @Test fun embed() = parses("https://www.youtube.com/embed/$id")
    @Test fun live() = parses("https://www.youtube.com/live/$id?feature=share")
    @Test fun musicLink() = parses("https://music.youtube.com/watch?v=$id&feature=share")
    @Test fun sharedWithText() = parses("Check this out: https://youtu.be/$id")

    @Test fun empty() = assertNull(VideoRules.parseVideoId(""))
    @Test fun tooShort() = assertNull(VideoRules.parseVideoId("2N0ShfOOEq"))
    @Test fun tooLong() = assertNull(VideoRules.parseVideoId("2N0ShfOOEq45"))
    @Test fun channelLink() = assertNull(VideoRules.parseVideoId("https://www.youtube.com/@somechannel"))
    @Test fun otherSite() = assertNull(VideoRules.parseVideoId("https://example.com/page"))
}
