package com.myfilmcamera.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class Mp4NrMetaTest {

    /** メモリ上のファイル */
    private class MemIo(var b: ByteArray) : Mp4Timecode.Io {
        override fun size() = b.size.toLong()
        override fun read(pos: Long, n: Int) = b.copyOfRange(pos.toInt(), pos.toInt() + n)
        override fun write(pos: Long, data: ByteArray) {
            val end = pos.toInt() + data.size
            if (end > b.size) b = b.copyOf(end)
            data.copyInto(b, pos.toInt())
        }
        override fun truncate(length: Long) { b = b.copyOf(length.toInt()) }
    }

    private fun box(type: String, body: ByteArray) =
        ByteBuffer.allocate(8 + body.size).putInt(8 + body.size).put(type.toByteArray()).put(body).array()

    private fun fakeMp4() = box("ftyp", "isom\u0000\u0000\u0000\u0000".toByteArray()) + box("mdat", ByteArray(20)) + box("moov", ByteArray(12))

    @Test
    fun appendThenRead_andPlayersSeeOnlyAnExtraBox() {
        val io = MemIo(fakeMp4())
        assertNull(Mp4NrMeta.read(io))
        val before = io.b.size
        val csv = "# head\nkind,t,cam\nS,0.000,2\nM,1.250,3\n"
        Mp4NrMeta.append(io, csv)
        assertEquals(csv, Mp4NrMeta.read(io))
        // 既存の部分は変わらない
        assertTrue(io.b.copyOf(before).contentEquals(fakeMp4()))
    }

    @Test
    fun sliceKeepsRangeAndShiftsTime() {
        val csv = "# head\nkind,t,cam\nS,0.000,2\nS,2.000,2\nM,3.500,2\nS,9.000,3\n"
        val out = Mp4NrMeta.slice(csv, 2.0, 4.0).lines().filter { it.isNotEmpty() }
        assertEquals(listOf("# head", "kind,t,cam", "S,0.000,2", "M,1.500,2"), out)
    }
}
