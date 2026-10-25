package com.myfilmcamera.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class Mp4TimecodeTest {

    private class FileIo(private val f: RandomAccessFile) : Mp4Timecode.Io {
        override fun size() = f.length()
        override fun read(pos: Long, n: Int): ByteArray { val b = ByteArray(n); f.seek(pos); f.readFully(b); return b }
        override fun write(pos: Long, data: ByteArray) { f.seek(pos); f.write(data) }
        override fun truncate(length: Long) = f.setLength(length)
    }

    /** moov が末尾・先頭の両方で、書いたタイムコードを読み戻せる。結果は build/tc-test に残す（ffprobe で確かめる用） */
    @Test
    fun writeThenRead() {
        val outDir = File("build/tc-test").apply { mkdirs() }
        for (name in listOf("moov_end", "moov_front")) {
            val src = javaClass.getResourceAsStream("/tc/$name.mp4")!!.readBytes()
            val out = File(outDir, "$name.mp4")
            out.writeBytes(src)
            val start = (12L * 3600 + 34 * 60 + 56) * 30 + 10   // 12:34:56:10
            RandomAccessFile(out, "rw").use { f ->
                val io = FileIo(f)
                assertNull(Mp4Timecode.read(io))
                val frames = Mp4Timecode.write(io, start, 30)
                assertNotNull(name, frames)
                assertEquals(name, 60.0, frames!!.toDouble(), 2.0)
                assertEquals(name, start to 30, Mp4Timecode.read(io))
                // 2回目は書かない
                assertNull(Mp4Timecode.write(io, start, 30))
            }
            // MOV：ftyp を QuickTime の印に書き換えても、タイムコードは読める
            val mov = File(outDir, "$name.mov")
            out.copyTo(mov, overwrite = true)
            RandomAccessFile(mov, "rw").use { f ->
                val io = FileIo(f)
                assertEquals(true, Mp4Timecode.markQuickTime(io))
                assertEquals(name, start to 30, Mp4Timecode.read(io))
                assertEquals("qt  ", String(io.read(8, 4), Charsets.ISO_8859_1))
            }
        }
    }

    /** 無圧縮の音声（24bit）を書き足して読み戻せる。書いたファイル（build/tc-test の _lpcm.mov）は CI の ffprobe で確かめる */
    @Test
    fun appendLpcmThenRead() {
        val outDir = File("build/tc-test").apply { mkdirs() }
        for (name in listOf("moov_end", "moov_front")) {
            val out = File(outDir, "${name}_lpcm.mov")
            out.writeBytes(javaClass.getResourceAsStream("/tc/$name.mp4")!!.readBytes())
            val rate = 48000
            val frames = 48000L * 3 / 2   // 1.5 秒（動画より短い）
            // 左 440Hz・右 880Hz の正弦波（24bit）
            fun sample(i: Long, ch: Int): Int = (Math.sin(2 * Math.PI * (if (ch == 0) 440 else 880) * i / rate) * 0.5 * 8388607).toInt()
            fun bytes(from: Long, n: Int): ByteArray {
                val b = ByteArray(n * 6)
                for (k in 0 until n) for (ch in 0..1) {
                    val v = sample(from + k, ch); val p = k * 6 + ch * 3
                    b[p] = v.toByte(); b[p + 1] = (v shr 8).toByte(); b[p + 2] = (v shr 16).toByte()
                }
                return b
            }
            RandomAccessFile(out, "rw").use { f ->
                val io = FileIo(f)
                assertEquals(name, frames, Mp4Timecode.appendLpcm(io, rate, 2, frames) { a, n -> bytes(a, n) })
                // 続けてタイムコード・MOV の印（録画を止めたときと同じ順）
                assertNotNull(Mp4Timecode.write(io, 30L * 3600 * 10, 30))
                Mp4Timecode.markQuickTime(io)
                val l = Mp4Timecode.readLpcm(io)
                assertNotNull(name, l)
                assertEquals(rate, l!!.rate); assertEquals(2, l.channels); assertEquals(frames, l.frames)
                val read = Mp4Timecode.lpcmReader(io, l)
                for (from in listOf(0L, 4799L, 4800L, 50000L, frames - 10)) {
                    assertEquals("$name $from", bytes(from, 10).toList(), read(from, 10).toList())
                }
                assertEquals(30L * 3600 * 10 to 30, Mp4Timecode.read(io))
            }
        }
    }

    @Test
    fun format() {
        assertEquals("12:34:56:10", Timecode.format((12L * 3600 + 34 * 60 + 56) * 30 + 10, 30))
        assertEquals("00:00:00:00", Timecode.format(24L * 3600 * 24, 24))
        assertEquals(30L * 3600 * 24 - 1, Timecode.wrap(-1, 30))
    }
}
