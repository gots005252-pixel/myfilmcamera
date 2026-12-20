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
    fun recovered(gapMs: Long, poseDeg: Float, gyroDeg: Float, moveMm: Float, newSegment: Boolean) {
        if (recoveries.size < 30) recoveries += "gap ${gapMs}ms rot pose %.1f gyro %.1f move %.0fmm%s".format(poseDeg, gyroDeg, moveMm, if (newSegment) " NEW SEGMENT" else "")
    }
    /** v0.89.0：箱のずれの見張り（写真ごとの照合の数・食い違い） */
    @Volatile var driftChecks = 0
    /** v0.90.0：ぼけで撮らなかった写真、ピントの補助の回数、補助中の AF の位置と目安の差 [D] */
    @Volatile var unsharp = 0
    @Volatile var focusAssists = 0
    private val focusE = Stat()
    fun focusErr(d: Float) = synchronized(this) { focusE.add(d.toDouble()) }
    private val drifts = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private val driftS = Stat()
    /** counted：組が判定に足りた（ScanDrift.MIN_PAIRS 以上） */
    fun drift(photo: Int, pairs: Int, medPx: Float, flagged: Boolean, counted: Boolean) {
        driftChecks++
        if (counted) synchronized(this) { driftS.add(medPx.toDouble()) }
        if (flagged && drifts.size < 40) drifts += "photo $photo pairs $pairs med %.2fpx".format(medPx)
    }
    val verdicts = IntArray(ScanGuide.Verdict.entries.size)
    private val lag = Stat(); private val matchS = Stat(); private val blurS = Stat(); private val grav = Stat(); private val expo = Stat()
    private val isoS = Stat(); private val motionS = Stat()

    class Stat {
        var n = 0; var sum = 0.0; var min = Double.MAX_VALUE; var max = -Double.MAX_VALUE
        fun add(x: Double) { n++; sum += x; if (x < min) min = x; if (x > max) max = x }
        fun avg() = if (n == 0) 0.0 else sum / n
        override fun toString() = if (n == 0) "-" else "avg %.2f min %.2f max %.2f (n=%d)".format(avg(), min, max, n)
    }

    fun reset() {
        glFrames = 0; tracking = 0; noDepth = 0; sameDepth = 0; depth = 0; noPose = 0; busy = 0; used = 0
        integrateMsSum = 0; integrateMsMax = 0; previewMs = 0; buildMs = 0; lastError = null; errors = 0
        verdicts.fill(0); lostBy.clear(); recoveries.clear(); driftChecks = 0; drifts.clear(); unsharp = 0; focusAssists = 0; depthBase = "-"; photos = 0; photoMsSum = 0; photoSize = "-"
        synchronized(this) { lag.n = 0; lag.sum = 0.0; lag.min = Double.MAX_VALUE; lag.max = -Double.MAX_VALUE
            blurS.n = 0; blurS.sum = 0.0; blurS.min = Double.MAX_VALUE; blurS.max = -Double.MAX_VALUE
            grav.n = 0; grav.sum = 0.0; grav.min = Double.MAX_VALUE; grav.max = -Double.MAX_VALUE
            matchS.n = 0; matchS.sum = 0.0; matchS.min = Double.MAX_VALUE; matchS.max = -Double.MAX_VALUE
            expo.n = 0; expo.sum = 0.0; expo.min = Double.MAX_VALUE; expo.max = -Double.MAX_VALUE
            for (st in listOf(isoS, motionS, driftS, focusE)) { st.n = 0; st.sum = 0.0; st.min = Double.MAX_VALUE; st.max = -Double.MAX_VALUE } }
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
            "可${v(ScanGuide.Verdict.OK)} ぶれ${v(ScanGuide.Verdict.BLUR)} 重力${v(ScanGuide.Verdict.GRAVITY)} 近${v(ScanGuide.Verdict.TOO_CLOSE)} 待$busy 使$used ${avg}ms" +
            (if (errors > 0) "\n誤り$errors $lastError" else "")
    }

    fun report(version: String, t: Tsdf?, m: Mesh?, frames: Int): String = buildString {
        append("MyFilmCamera 3D scan diag\napp $version\n")
        append("glFrames $glFrames tracking $tracking lost $lostBy\n")
        if (recoveries.isNotEmpty()) append("recovered:\n  " + recoveries.joinToString("\n  ") + "\n")
        append("focus assists $focusAssists errD $focusE unsharpSkipped $unsharp\n")
        append("drift checks $driftChecks medPx $driftS flagged ${drifts.size}\n")
        if (drifts.isNotEmpty()) append("  " + drifts.joinToString("\n  ") + "\n")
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
