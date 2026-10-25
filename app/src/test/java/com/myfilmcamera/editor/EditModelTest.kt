package com.myfilmcamera.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditModelTest {
    private fun src(label: String, durS: Double, tcStartS: Long?, fps: Int = 30) = EditSource(
        uri = "content://$label", name = "$label.mp4", label = label, durationUs = (durS * 1e6).toLong(), fps = fps,
        tcStartFrames = tcStartS?.let { it * fps }, tcFps = fps, width = 1920, height = 1080, rotation = 0,
        lpcm = false, hasAudio = true, mov = false,
    )

    @Test
    fun splitDeleteMove() {
        var e = EditState.of(listOf(src("A", 10.0, 100), src("B", 5.0, 200)))
        assertEquals(15_000_000L, e.totalUs)
        e = e.split(4_000_000)
        assertEquals(3, e.segments.size)
        assertEquals(Segment(0, 0, 4_000_000), e.segments[0])
        assertEquals(Segment(0, 4_000_000, 10_000_000), e.segments[1])
        e = e.move(2, -1)
        assertEquals(1, e.segments[1].src)
        e = e.delete(0)
        assertEquals(11_000_000L, e.totalUs)
        assertEquals(1, e.segments[0].src)
    }

    @Test
    fun timecodeMapping() {
        val e = EditState.of(listOf(src("A", 10.0, 3600)))   // 01:00:00:00 から
        assertEquals(3600L * 30 + 2 * 30 + 15, e.tcFramesAt(2_500_000)!!.first)
        assertEquals("01:00:02:15", EditState.tcText(e.tcFramesAt(2_500_000)!!.first, 30))
        // TC で移動・TC で切る
        val tc = EditState.parseTc("01:00:05:00", 30)!!
        assertEquals(5_000_000.0, e.timeOfTc(tc)!!.toDouble(), 40.0)
        val t = e.trimByTc(0, inTcUs = EditState.parseTc("01:00:01:00", 30), outTcUs = EditState.parseTc("01:00:03:00", 30))
        assertEquals(2_000_000.0, t.totalUs.toDouble(), 40.0)
        assertEquals(3600L * 30 + 30, t.outputTc()!!.first)
        assertNull(EditState.parseTc("25:00:00:00", 30))
        assertEquals(EditState.parseTc("00:00:01:05", 30), EditState.parseTc("1:05", 30))
    }

    @Test
    fun frameRoundTrip() {
        for (fps in listOf(24, 25, 30, 60)) for (f in listOf(0L, 1L, 29L, 123456L)) {
            val us = EditState.framesToUs(f, fps)
            assertEquals(f, us * fps / 1_000_000L)
        }
    }

    @Test
    fun multicamSwitchKeepsTimecodeAndAudio() {
        // A：100〜160秒、B：110〜150秒 → 重なりは 110〜150
        val a = src("A", 60.0, 100); val b = src("B", 40.0, 110)
        var e = EditState.multicam(listOf(a, b))!!
        assertEquals(40_000_000L, e.totalUs)
        assertEquals(110L * 30, e.outputTc()!!.first)
        e = e.switchCamera(10_000_000, 1)
        assertEquals(2, e.segments.size)
        assertEquals(1, e.segments[1].src)
        // B の片も同じタイムコード（120秒）から
        assertEquals(120L * 30, e.tcFramesAt(10_000_000)!!.first)
        assertEquals(e.totalUs, 40_000_000L)
        // 音は A のまま、同じタイムコードの所
        val (srcA, startA) = e.audioFor(1)
        assertEquals(0, srcA); assertEquals(20_000_000.0, startA.toDouble(), 40.0)
        // 戻す
        e = e.switchCamera(20_000_000, 0)
        assertEquals(3, e.segments.size)
        assertEquals(130L * 30, e.tcFramesAt(20_000_000)!!.first)
        assertNull(EditState.multicam(listOf(a, src("C", 5.0, 500))))
    }

    @Test
    fun deleteShiftsTitles() {
        var e = EditState.of(listOf(src("A", 10.0, null), src("B", 10.0, null)))
        e = e.copy(titles = listOf(Title(1, "a", 2_000_000, 4_000_000), Title(2, "b", 12_000_000, 14_000_000), Title(3, "c", 9_000_000, 11_000_000)))
        e = e.delete(0)
        assertEquals(listOf(2L), e.titles.filter { it.id == 2L }.map { it.id })
        assertEquals(2_000_000L, e.titles.first { it.id == 2L }.startUs)
        assertTrue(e.titles.none { it.id == 1L })
        assertNotNull(e.titles.firstOrNull { it.id == 3L })
    }
}
