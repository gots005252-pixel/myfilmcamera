package com.myfilmcamera.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * 音声トラックの書き足し（v0.47.0）：主（処理後・再生される）と副（処理前・再生されない）の 2 本。
 * 書いたファイルは build/tc-test に残し、CI の ffprobe で確かめる（_2lpcm.mov・_aac2.mp4）。
 */
class Mp4AudioTest {
    private class FileIo(private val f: RandomAccessFile) : Mp4Timecode.Io {
        override fun size() = f.length()
        override fun read(pos: Long, n: Int): ByteArray { val b = ByteArray(n); f.seek(pos); f.readFully(b); return b }
        override fun write(pos: Long, data: ByteArray) { f.seek(pos); f.write(data) }
        override fun truncate(length: Long) = f.setLength(length)
    }

    /** tkhd の flags（再生する = 1 のビット）を読む */
    private fun enabledFlags(f: File): List<Boolean> {
        val b = f.readBytes()
        val out = ArrayList<Boolean>()
        var i = 0
        while (i + 8 < b.size) {
            if (b[i] == 't'.code.toByte() && b[i + 1] == 'k'.code.toByte() && b[i + 2] == 'h'.code.toByte() && b[i + 3] == 'd'.code.toByte()) {
                // この trak が音声か（後ろの hdlr を探す）
                val rest = String(b, i, minOf(400, b.size - i), Charsets.ISO_8859_1)
                if (rest.indexOf("soun") in 0 until 300) out += (b[i + 7].toInt() and 1) == 1
            }
            i++
        }
        return out
    }

    @Test
    fun twoLpcmTracks() {
        val outDir = File("build/tc-test").apply { mkdirs() }
        val out = File(outDir, "moov_end_2lpcm.mov")
        out.writeBytes(javaClass.getResourceAsStream("/tc/moov_end.mp4")!!.readBytes())
        val frames = 48000L
        fun bytes(seed: Int, from: Long, n: Int) = ByteArray(n * 6) { ((from * 6 + it) * seed).toByte() }
        RandomAccessFile(out, "rw").use { f ->
            val io = FileIo(f)
            base = Mp4Timecode.audioTrackCount(io)   // 試料の MP4 には元の AAC が 1 本ある
            assertEquals(frames, Mp4Timecode.appendLpcm(io, 48000, 2, frames, enabled = true) { a, n -> bytes(3, a, n) })
            assertEquals(frames, Mp4Timecode.appendLpcm(io, 48000, 2, frames, enabled = false) { a, n -> bytes(5, a, n) })
            assertNotNull(Mp4Timecode.write(io, 30L * 3600, 30))
            Mp4Timecode.markQuickTime(io)
            val all = Mp4Timecode.readLpcmAll(io)
            assertEquals(2, all.size)
            assertEquals(bytes(3, 100, 10).toList(), Mp4Timecode.lpcmReader(io, all[0])(100, 10).toList())
            assertEquals(bytes(5, 100, 10).toList(), Mp4Timecode.lpcmReader(io, all[1])(100, 10).toList())
            assertEquals(base + 2, Mp4Timecode.audioTrackCount(io))
        }
        assertEquals(listOf(true, false), enabledFlags(out).takeLast(2))
    }

    /** 空き容量が足りずに書き足しが途中で失敗しても、元の動画が残る */
    @Test
    fun failedAppendKeepsTheVideo() {
        for (name in listOf("moov_end", "moov_front")) {
            val src = javaClass.getResourceAsStream("/tc/$name.mp4")!!.readBytes()
            val out = File.createTempFile("full", ".mp4").apply { writeBytes(src); deleteOnExit() }
            RandomAccessFile(out, "rw").use { f ->
                val io = FileIo(f)
                // 元の大きさより 1000 バイト先までしか書けない
                val full = object : Mp4Timecode.Io by io {
                    override fun write(pos: Long, data: ByteArray) {
                        val room = (src.size + 1000L - pos).toInt()
                        if (data.size > room) { io.write(pos, data.copyOf(maxOf(0, room))); error("空きがない") }
                        io.write(pos, data)
                    }
                }
                val before = Mp4Timecode.audioTrackCount(io)
                assertTrue(runCatching { Mp4Timecode.appendLpcm(full, 48000, 2, 48000L) { _, n -> ByteArray(n * 6) } }.isFailure)
                assertTrue(runCatching { Mp4Timecode.appendAac(full, 48000, 2, byteArrayOf(0x11, 0x90.toByte()), IntArray(40) { 300 }, 256000, true) { _, n -> ByteArray(n) } }.isFailure)
                assertEquals(before, Mp4Timecode.audioTrackCount(io))
                // 書き直したあとも、続きの書き足しができる
                assertNotNull(Mp4Timecode.write(io, 0L, 30))
            }
        }
    }

    private var base = 0

    @Test
    fun twoAacTracksAndRoles() {
        val outDir = File("build/tc-test").apply { mkdirs() }
        val out = File(outDir, "moov_end_aac2.mp4")
        out.writeBytes(javaClass.getResourceAsStream("/tc/moov_end.mp4")!!.readBytes())
        // AAC-LC・48 kHz・ステレオの無音のフレーム（hls.js と同じもの）と AudioSpecificConfig
        val silent = byteArrayOf(0x21, 0x00, 0x49, 0x90.toByte(), 0x02, 0x19, 0x00, 0x23, 0x80.toByte())
        val asc = byteArrayOf(0x11, 0x90.toByte())
        val n = 48000 * 3 / 1024   // 3 秒分（動画より長い → 動画の長さで切られる）
        val sizes = IntArray(n) { silent.size }
        val data = { from: Long, k: Int -> ByteArray(k) { silent[((from + it) % silent.size).toInt()] } }
        RandomAccessFile(out, "rw").use { f ->
            val io = FileIo(f)
            base = Mp4Timecode.audioTrackCount(io)
            val w1 = Mp4Timecode.appendAac(io, 48000, 2, asc, sizes, 256_000, true, data)
            val w2 = Mp4Timecode.appendAac(io, 48000, 2, asc, sizes, 256_000, false, data)
            assertNotNull(w1); assertEquals(w1, w2)
            println("::notice::AAC tracks: wrote ${w1} access units each of $n")
            assertEquals(true, w1!! < n)   // 動画は約 2 秒
            assertNotNull(Mp4Timecode.write(io, 30L * 3600, 30))
            assertEquals(base + 2, Mp4Timecode.audioTrackCount(io))
            // 役割をそろえ直す（切り出しの後と同じ）：最初の音声だけ再生する
            assertEquals(base + 2, Mp4Timecode.setAudioRoles(io))
        }
        assertEquals(listOf(true) + List(base + 1) { false }, enabledFlags(out))
    }

    @Test
    fun floatLpcmTrack() {
        val outDir = File("build/tc-test").apply { mkdirs() }
        val out = File(outDir, "moov_end_f32.mov")
        out.writeBytes(javaClass.getResourceAsStream("/tc/moov_end.mp4")!!.readBytes())
        val frames = 48000L
        // 0 dBFS を超える値（±1.5）も入る 440 Hz
        fun bytes(from: Long, n: Int): ByteArray {
            val b = java.nio.ByteBuffer.allocate(n * 8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until n) { val v = (1.5 * Math.sin(2 * Math.PI * 440 * (from + i) / 48000)).toFloat(); b.putFloat(v); b.putFloat(-v) }
            return b.array()
        }
        RandomAccessFile(out, "rw").use { f ->
            val io = FileIo(f)
            assertEquals(frames, Mp4Timecode.appendLpcm(io, 48000, 2, frames, enabled = true, float32 = true) { a, n -> bytes(a, n) })
            Mp4Timecode.markQuickTime(io)
            val l = Mp4Timecode.readLpcmAll(io).last()
            assertEquals(true, l.float); assertEquals(8, l.bytesPerFrame)
            assertEquals(bytes(1000, 10).toList(), Mp4Timecode.lpcmReader(io, l)(1000, 10).toList())
        }
    }
}
