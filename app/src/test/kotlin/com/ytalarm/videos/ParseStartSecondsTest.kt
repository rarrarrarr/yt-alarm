package com.ytalarm.videos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParseStartSecondsTest {
    private val id = "TTkZt8r2lko"

    private fun start(input: String) = VideoRules.parseStartSeconds(input)

    @Test fun secondsWithS() = assertEquals(57, start("https://www.youtube.com/watch?v=$id&t=57s"))
    @Test fun plainSeconds() = assertEquals(57, start("https://youtu.be/$id?t=57"))
    @Test fun minutesAndSeconds() = assertEquals(90, start("https://www.youtube.com/watch?v=$id&t=1m30s"))
    @Test fun hoursMinutesSeconds() = assertEquals(3723, start("https://www.youtube.com/watch?v=$id&t=1h2m3s"))
    @Test fun minutesOnly() = assertEquals(120, start("https://www.youtube.com/watch?v=$id&t=2m"))
    @Test fun firstParam() = assertEquals(42, start("https://www.youtube.com/watch?t=42&v=$id"))
    @Test fun shareSheet() = assertEquals(57, start("https://youtu.be/$id?si=AbCdEfGhIjKlMnOp&t=57"))
    @Test fun startParam() = assertEquals(30, start("https://www.youtube.com/embed/$id?start=30"))
    @Test fun hash() = assertEquals(57, start("https://www.youtube.com/watch?v=$id#t=57"))

    @Test fun none() = assertNull(start("https://www.youtube.com/watch?v=$id"))
    @Test fun bareId() = assertNull(start(id))
    @Test fun zero() = assertNull(start("https://youtu.be/$id?t=0"))
    @Test fun garbage() = assertNull(start("https://youtu.be/$id?t=abc"))
    @Test fun otherParamEndingInT() = assertNull(start("https://www.youtube.com/watch?v=$id&list=PL123&at=5"))
    @Test fun outOfOrder() = assertNull(start("https://youtu.be/$id?t=30s1m"))
}
