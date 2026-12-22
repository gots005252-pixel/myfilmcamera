package com.myfilmcamera.scan3d
import java.io.File
import kotlin.math.abs
/** 記録した AF の動きで ScanFocus を試す：<1 行＝時刻 ms・AF [D]・距離 m（無ければ −1）・写真なら AF [D]（でなければ −1）>。外れている間は記録どおり動き、ロックは 3 コマ遅れて効くとする */
fun main(a: Array<String>) {
    val r = File(a[0]).readLines().map { l -> l.split(" ").map { it.toDouble() } }; val s = ScanFocus()
    val all = r.filter { it[3] >= 0 && it[2] > 0 }.map { it[3] - 1 / it[2] }.sorted(); val off = all[all.size / 2]
    var hold = -1f; var pend = -1; var act = ScanFocus.Act.NONE; val n = IntArray(3); val b0 = IntArray(3); val b1 = IntArray(3); var lk = 0
    for ((i, x) in r.withIndex()) {
        if (i == pend) { hold = if (act == ScanFocus.Act.LOCK) x[1].toFloat() else -1f; pend = -1 }
        val f = if (hold >= 0) hold else x[1].toFloat(); val d = if (x[2] > 0) x[2].toFloat() else null
        if (x[3] >= 0) s.sharp(f, d)
        val c = s.step(x[0].toLong(), f, d, hold >= 0); if (c != ScanFocus.Act.NONE) { act = c; pend = i + 3 }
        if (d != null) { val g = 1 / x[2] + off; val k = (i * 3 / r.size); n[k]++; if (abs(x[1] - g) > 0.7) b0[k]++; if (abs(f - g) > 0.7) b1[k]++; if (hold >= 0) lk++ }
    }
    for (k in 0..2) println("${listOf("序盤", "中盤", "終盤")[k]}：合うべき位置から 0.7 D 超の時間 %.1f%% → %.1f%%".format(100.0 * b0[k] / n[k], 100.0 * b1[k] / n[k])); println("ロック中 %.0f%%  $s".format(100.0 * lk / n.sum()))
}
