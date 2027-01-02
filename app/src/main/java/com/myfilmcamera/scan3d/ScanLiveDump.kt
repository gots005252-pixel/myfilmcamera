package com.myfilmcamera.scan3d

import java.util.Locale

/**
 * 撮影中に見いだした面・形を、手元で読み直せる JSON（live.json）にする。Android に依らない。
 * 座標はアンカー基準 [m]（scan.json の姿勢と同じ。+Y が上、机の高さが floorY）。surfaces.txt は人が読む要約で、軸の向き・点の範囲が足りない。
 * surfs：type・frame（o, ex, ey, ez）・係数 c（ScanSurf の定義）・支えた点 pts（位置と向き 6 値ずつ）。history：写真の枚数ごとの途中の様子（点は持たない）
 */
object ScanLiveDump {
    const val MAX_CHARS = 1_000_000 // 記録 1 件の増え方の上限（ASCII なので約 1 MB）

    fun json(surfs: List<ScanSurf.Surf>, confirmed: List<ScanSurf.Surf>, spines: List<ScanSpine.Spine>, shown: ScanLiveMap.Shown?, forms: ScanForms.Forms?, history: List<String>, floorY: Float): String? {
        if (surfs.isEmpty() && spines.isEmpty() && shown == null && forms == null && history.isEmpty()) return null
        fun build(pts: Boolean, hist: Boolean) = buildString {
            append("{\"version\":1,\"unit\":\"m\",\"floorY\":").append(g(floorY.toDouble()))
            append(",\"surfs\":").append(list(surfs) { surf(it, it in confirmed, pts) })
            append(",\"spines\":").append(list(spines, ::spine))
            if (shown != null) {
                append(",\"lines\":").append(fix(shown.lines)).append(",\"arcs\":").append(fix(shown.arcs))
                append(",\"faces\":").append(list(shown.faces, ::face))
                append(",\"circles\":").append(list(shown.circles) { nums(it) })
                append(",\"axes\":").append(list(shown.axes, ::axis))
                append(",\"bends\":").append(list(shown.bends, ::spine))
            }
            if (forms != null) append(",\"forms\":").append(forms(forms))
            if (hist) append(",\"history\":").append(list(history) { it })
            append("}")
        }
        // 大きすぎるときは点 → 途中の様子の順に落とす
        var s = build(true, true)
        if (s.length > MAX_CHARS) s = build(false, true)
        if (s.length > MAX_CHARS) s = build(false, false)
        return s
    }

    /** 途中の様子 1 回分（確かめた面・その時の面と立体） */
    fun snapshot(photos: Int, confirmed: List<ScanSurf.Surf>, shown: ScanLiveMap.Shown?, forms: ScanForms.Forms?): String =
        "{\"photos\":$photos,\"surfs\":" + list(confirmed) { surf(it, true, false) } +
            ",\"faces\":" + list(shown?.faces ?: emptyList(), ::face) + ",\"axes\":" + list(shown?.axes ?: emptyList(), ::axis) +
            ",\"bodies\":" + list(forms?.bodies ?: emptyList(), ::body) + "}"

    private fun surf(s: ScanSurf.Surf, ok: Boolean, pts: Boolean) =
        "{\"type\":\"${s.type}\",\"face\":${s.face},\"confirmed\":$ok,\"n\":${s.n},\"hits\":${s.hits},\"rms\":${g(s.rms)},\"o\":${nums(s.o)},\"ex\":${nums(s.ex)},\"ey\":${nums(s.ey)},\"ez\":${nums(s.ez)},\"c\":${nums(s.c)}" +
            (if (pts) ",\"pts\":" + fix(s.pts) else "") + "}"
    private fun spine(s: ScanSpine.Spine) = "{\"kind\":\"${s.kind}\",\"r\":${g(s.r)},\"bend\":${g(s.bend)},\"dev\":${g(s.dev)},\"support\":${s.support},\"path\":${list(s.path) { nums(it) }}}"
    private fun face(f: ScanFace.Face) = "{\"n\":${nums(f.n)},\"area\":${g(f.area)},\"pts\":${list(f.pts) { nums(it) }}}"
    private fun axis(a: ScanAxis.Axis) = "{\"kind\":\"${a.kind}\",\"o\":${nums(a.o)},\"d\":${nums(a.d)},\"lo\":${g(a.lo)},\"hi\":${g(a.hi)},\"support\":${a.support},\"weight\":${g(a.weight)},\"rings\":${list(a.rings) { nums(it) }}}"
    private fun body(b: ScanForms.Body) = "{\"o\":${nums(b.o)},\"d\":${nums(b.d)},\"h0\":${g(b.h0)},\"h1\":${g(b.h1)},\"r0\":${g(b.r0)},\"r1\":${g(b.r1)},\"q\":${g(b.q)},\"score\":${g(b.score)}}"
    private fun forms(f: ScanForms.Forms) = "{\"curves\":" + list(f.curves) { c -> "{\"closed\":${c.closed},\"score\":${g(c.score)},\"bent\":[${c.bent.joinToString(",")}],\"pts\":${list(c.pts) { nums(it) }}}" } +
        ",\"bodies\":" + list(f.bodies, ::body) +
        ",\"bars\":" + list(f.bars) { b -> "{\"a\":${g(b.a)},\"b\":${g(b.b)},\"n\":${nums(b.n)},\"score\":${g(b.score)},\"path\":${list(b.path) { nums(it) }}}" } + "}"

    private fun <T> list(l: List<T>, f: (T) -> String) = l.joinToString(",", "[", "]", transform = f)
    // JSON に NaN・無限大は書けないので null
    private fun g(x: Double) = if (x.isNaN() || x.isInfinite()) "null" else "%.6g".format(Locale.US, x)
    private fun nums(a: DoubleArray) = a.joinToString(",", "[", "]") { g(it) }
    /** 点の並び：0.1 mm まで */
    private fun fix(a: FloatArray) = a.joinToString(",", "[", "]") { if (it.isNaN() || it.isInfinite()) "null" else "%.4f".format(Locale.US, it) }
}
