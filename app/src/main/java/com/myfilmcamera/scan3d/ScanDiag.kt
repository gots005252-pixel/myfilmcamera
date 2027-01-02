package com.myfilmcamera.scan3d

/**
 * 3D スキャンの診断の数え上げ（v0.56.1）。コマがどこで捨てられたかを、画面の 1 行と diag.txt に出す。
 * GL スレッドと worker から書くが、目安の数なので厳密な同期はしない。
 */
class ScanDiag {
    @Volatile var glFrames = 0
    @Volatile var tracking = 0
    @Volatile var noDepth = 0      // 深度がまだ出ていない
    @Volatile var sameDepth = 0    // 前と同じ深度
    @Volatile var depth = 0        // 新しい深度
    @Volatile var noPose = 0       // 深度の時刻に合うコマの姿勢が見つからない
    @Volatile var busy = 0         // 積み上げが追いつかず見送った
    @Volatile var used = 0
    @Volatile var integrateMsSum = 0L
    @Volatile var integrateMsMax = 0L
    @Volatile var previewMs = 0L
    @Volatile var buildMs = 0L
    @Volatile var lastError: String? = null
    @Volatile var errors = 0
    @Volatile var depthBase = "-"
    @Volatile var cameraConfigs = "-"
    @Volatile var refineLog = "-"
    @Volatile var cameraChosen = "-"
    /** シャッターの方式と今の値（v0.73.0） */
    @Volatile var shutter = "-"
    @Volatile var photos = 0
    @Volatile var photoMsSum = 0L
    @Volatile var photoSize = "-"
    fun photo(ms: Long, w: Int, h: Int) { photos++; photoMsSum += ms; photoSize = "${w}x$h" }
    private val lostBy = java.util.concurrent.ConcurrentHashMap<String, Int>()
    fun lost(reason: String) { lostBy.merge(reason, 1, Int::plus) }
    /** 追跡が戻った記録（v0.63.0）：外れていた時間、回転（姿勢の差とジャイロ）、移動、区切ったか */
    private val recoveries = java.util.concurrent.ConcurrentLinkedQueue<String>()
    fun recovered(gapMs: Long) { if (recoveries.size < 30) recoveries += "gap ${gapMs}ms" }
    /** v0.89.0：箱のずれの見張り（写真ごとの照合の数・食い違い） */
    @Volatile var trackN = 0; @Volatile var trackUnsure = 0
    /** v0.90.0：ぼけで撮らなかった写真、AF が目安から外れた回数（v0.100.0：数えるだけで、レンズは動かさない） */
    /** 利用者が「撮れない」と外した升の数 */
    @Volatile var skipped = 0
    /** v0.135.0：向きの中心を物へ移した回数と最後の移動 [mm]、そろえた露出を変えた回数、静止画の物の明るさ */
    @Volatile var recentered = 0; @Volatile var centerMm = 0f; @Volatile var exposureMoves = 0
    private val stillY = Stat()
    fun stillLuma(y: Float) { if (y >= 0) synchronized(this) { stillY.add(y.toDouble()) } }
    @Volatile var unsharp = 0
    @Volatile var focusOff = 0; @Volatile var focusN = 0; @Volatile var focusInfo = ""
    // v0.100.0：詰まりの見張り。カメラのコマの間（100 ms 超＝映像が止まった）、GL の 1 コマの所要、部品の検出・曲面の当てはめの所要
    @Volatile var stalls = 0
    private val camGapS = Stat(); private val glS = Stat(); private val liveS = Stat(); private val surfS = Stat()
    fun camGap(ms: Double) = synchronized(this) { camGapS.add(ms); if (ms > 100) stalls++ }
    fun gl(ms: Double) = synchronized(this) { glS.add(ms) }
    fun live(ms: Long) = synchronized(this) { liveS.add(ms.toDouble()) }
    fun surf(ms: Long) = synchronized(this) { surfS.add(ms.toDouble()) }
    private val trackMoves = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private val trackS = Stat(); private val trackGap = Stat()
    /** v0.111.0：位置の確認 1 回（ScanTrack） */
    fun track(idx: Int, r: ScanTrack.Report, ms: Long) {
        trackN++; if (r.state == ScanTrack.State.UNSURE) trackUnsure++
        synchronized(this) { trackS.add(ms.toDouble()); if (r.gapMm >= 0 && !r.moved) trackGap.add(r.gapMm.toDouble()) }
        if (r.moved && trackMoves.size < 40) trackMoves += "photo $idx $r"
    }
    /** 箱を置くとき、物の裏の机の点から手前へ寄せた長さ [mm]（撮影の前に決まるので reset しない） */
    @Volatile var tapPulledMm = 0f
    val verdicts = IntArray(ScanGuide.Verdict.entries.size)
    private val lag = Stat(); private val matchS = Stat(); private val blurS = Stat(); private val grav = Stat(); private val expo = Stat()
    private val isoS = Stat(); private val motionS = Stat()

    class Stat {
        var n = 0; var sum = 0.0; var min = Double.MAX_VALUE; var max = -Double.MAX_VALUE
        fun add(x: Double) { n++; sum += x; if (x < min) min = x; if (x > max) max = x }
        fun reset() { n = 0; sum = 0.0; min = Double.MAX_VALUE; max = -Double.MAX_VALUE }
        fun avg() = if (n == 0) 0.0 else sum / n
        override fun toString() = if (n == 0) "-" else "avg %.2f min %.2f max %.2f (n=%d)".format(avg(), min, max, n)
    }

    fun reset() {
        glFrames = 0; tracking = 0; noDepth = 0; sameDepth = 0; depth = 0; noPose = 0; busy = 0; used = 0
        integrateMsSum = 0; integrateMsMax = 0; previewMs = 0; buildMs = 0; lastError = null; errors = 0
        verdicts.fill(0); refineLog = "-"; lostBy.clear(); recoveries.clear(); trackN = 0; trackUnsure = 0; trackMoves.clear(); unsharp = 0; skipped = 0; recentered = 0; centerMm = 0f; exposureMoves = 0; synchronized(this) { stillY.reset() }; focusOff = 0; focusN = 0; focusInfo = ""; stalls = 0; depthBase = "-"; photos = 0; photoMsSum = 0; photoSize = "-"
        synchronized(this) { for (st in listOf(lag, blurS, grav, matchS, expo, isoS, motionS, trackS, trackGap, camGapS, glS, liveS, surfS)) st.reset() }
    }

    fun verdict(v: ScanGuide.Verdict) { verdicts[v.ordinal]++ }
    fun depthLag(ms: Long) = synchronized(this) { lag.add(ms.toDouble()) }
    fun match(ms: Float) = synchronized(this) { matchS.add(ms.toDouble()) }
    fun blur(px: Float) = synchronized(this) { blurS.add(px.toDouble()) }
    fun gravity(deg: Float) = synchronized(this) { grav.add(deg.toDouble()) }
    fun exposure(s: Float) = synchronized(this) { expo.add(s * 1000.0) }
    fun iso(v: Int) = synchronized(this) { isoS.add(v.toDouble()) }
    fun motion(pxs: Float) = synchronized(this) { motionS.add(pxs.toDouble()) }
    fun integrated(count: Int, ms: Long) { used = count; integrateMsSum += ms; if (ms > integrateMsMax) integrateMsMax = ms }
    fun error(e: Throwable) { errors++; lastError = "${e.javaClass.simpleName}: ${e.message}" + e.stackTrace.take(4).joinToString("") { " @${it.fileName}:${it.lineNumber}" } }

    private fun v(x: ScanGuide.Verdict) = verdicts[x.ordinal]

    /** 画面の 1 行：映像 / 深度（新・同じ・なし）/ 姿勢なし / 判定（可・ぶれ・重力・近い）/ 見送り / 使った / 積み上げ ms */
    fun line(): String {
        if (glFrames == 0) return ""
        val avg = if (used == 0) 0 else integrateMsSum / used
        return "映像$glFrames 深度 新$depth 同$sameDepth 無$noDepth 姿勢無$noPose\n" +
            "可${v(ScanGuide.Verdict.OK)} ぶれ${v(ScanGuide.Verdict.BLUR)} 重力${v(ScanGuide.Verdict.GRAVITY)} 近${v(ScanGuide.Verdict.TOO_CLOSE)} 待$busy 使$used ${avg}ms 停止$stalls" +
            (if (errors > 0) "\n誤り$errors $lastError" else "")
    }

    fun report(version: String, t: Tsdf?, m: Mesh?, frames: Int): String = buildString {
        append("MyFilmCamera 3D scan diag\napp $version\n")
        append("glFrames $glFrames tracking $tracking lost $lostBy\n")
        if (recoveries.isNotEmpty()) append("recovered:\n  " + recoveries.joinToString("\n  ") + "\n")
        if (skipped > 0) append("coverage skipped $skipped\n")
        append("box tap pulled %.0f mm\n".format(tapPulledMm))
        append("guide recentered $recentered last %.0f mm; still exposure moved $exposureMoves objLuma ${synchronized(this@ScanDiag) { stillY.toString() }}\n".format(centerMm))
        append("focus off $focusOff / $focusN frames; $focusInfo; unsharpSkipped $unsharp\n")
        append("camGapMs ${synchronized(this@ScanDiag) { camGapS.toString() }} over100ms $stalls\n")
        append("glMs ${synchronized(this@ScanDiag) { glS.toString() }}\nliveMs ${synchronized(this@ScanDiag) { liveS.toString() }}\nsurfMs ${synchronized(this@ScanDiag) { surfS.toString() }}\n")
        append("track checks $trackN unsure $trackUnsure moved ${trackMoves.size} gapMm ${synchronized(this@ScanDiag) { trackGap.toString() }} ms ${synchronized(this@ScanDiag) { trackS.toString() }}\n")
        if (trackMoves.isNotEmpty()) append("  " + trackMoves.joinToString("\n  ") + "\n")
        append("depthIntrinsics $depthBase\n")
        append("cameraChosen $cameraChosen\n")
        append("shutter $shutter\n")
        append("cameraConfigs $cameraConfigs\n")
        append("photos $photos size $photoSize avgMs ${if (photos == 0) 0 else photoMsSum / photos}\n")
        append("depth new $depth same $sameDepth notYet $noDepth noPose $noPose\n")
        append("depthLagMs ${synchronized(this@ScanDiag) { lag.toString() }}\n")
        append("poseMatchMs ${synchronized(this@ScanDiag) { matchS.toString() }}\n")
        append("verdict ").append(ScanGuide.Verdict.entries.joinToString(" ") { "${it.name} ${verdicts[it.ordinal]}" }).append("\n")
        append("busy $busy used $used framesRecorded $frames\n")
        append("blurPx ${synchronized(this@ScanDiag) { blurS.toString() }}\n")
        append("gravityDegRaw ${synchronized(this@ScanDiag) { grav.toString() }}\n")
        append("exposureMs ${synchronized(this@ScanDiag) { expo.toString() }}\n")
        append("iso ${synchronized(this@ScanDiag) { isoS.toString() }}\n")
        append("motionPxPerS ${synchronized(this@ScanDiag) { motionS.toString() }}\n")
        append("integrateMs avg ${if (used == 0) 0 else integrateMsSum / used} max $integrateMsMax previewMs $previewMs buildMs $buildMs\n")
        append("tsdf voxel ${t?.voxel} box ${t?.boxSize} voxels ${t?.voxelCount} full ${t?.full}\n")
        append("mesh verts ${m?.vertexCount} tris ${m?.triangleCount}\n")
        append("refine:\n$refineLog\n")
        append("errors $errors last $lastError\n")
    }
}
