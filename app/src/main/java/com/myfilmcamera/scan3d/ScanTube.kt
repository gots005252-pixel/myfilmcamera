package com.myfilmcamera.scan3d

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.109.0：格子に積んだ点から、土台（大きな固まり）に付いた細い部品（蛇口の管・レバー・支柱）の骨組みを取り出す。
 * 土台＝半径 26 mm の球が入る固まりと、信頼できる元の面。そこから離れた測定点を隙間（34 mm まで）を渡ってつなぎ、
 * 土台からいちばん遠い点への道を順に取る。道を断面の中心へ寄せ、点までの距離の中央値を太さとする
 */
object ScanTube {
    class Bone(val p: List<DoubleArray>, val r: DoubleArray) { private val lo = DoubleArray(3) { k -> p.minOf { it[k] } - r.max() }; private val hi = DoubleArray(3) { k -> p.maxOf { it[k] } + r.max() }
        /** 表面までの符号付き距離（中が負）。遠ければ 1 */
        fun dist(x: Double, y: Double, z: Double): Double { if (x < lo[0] || y < lo[1] || z < lo[2] || x > hi[0] || y > hi[1] || z > hi[2]) return 1.0; var b = 1.0
            for (i in 0 until p.size - 1) { val a = p[i]; val c = p[i + 1]; val dx = c[0] - a[0]; val dy = c[1] - a[1]; val dz = c[2] - a[2]; val l = dx * dx + dy * dy + dz * dz; val t = if (l < 1e-12) 0.0 else (((x - a[0]) * dx + (y - a[1]) * dy + (z - a[2]) * dz) / l).coerceIn(0.0, 1.0); val ex = x - a[0] - t * dx; val ey = y - a[1] - t * dy; val ez = z - a[2] - t * dz; b = min(b, sqrt(ex * ex + ey * ey + ez * ez) - (r[i] + t * (r[i + 1] - r[i]))) }; return b } }
    const val CORE_M = 0.026; const val BASE_GAP = 0.013; const val LINK_M = 0.034; const val MAX_BONES = 6; const val MIN_HIT = 3   // 点とみなすのに要る、奥行きが一致した写真の数

    fun bones(f: FloatArray, w: FloatArray, hit: ByteArray, n: IntArray, lo: IntArray, vox: Double, dt: FloatArray, log: StringBuilder): List<Bone> {
        val nx = n[0]; val ny = n[1]; val nz = n[2]; val sz = f.size
        // 固まり：空と分かっていない所。中に球が入る所だけを残して元の大きさへ戻す（開き）
        val solid = BooleanArray(sz) { !(w[it] > 0.35f && f[it] > 0.4f) }; val e1 = edt(BooleanArray(sz) { !solid[it] }, n); val cr = (CORE_M / vox).toFloat(); val far0 = edt(BooleanArray(sz) { e1[it] > cr }, n)
        fun far(i: Int): Double { return min((far0[i] - cr).toDouble(), dt[i].toDouble()) * vox }
        // 測れた面の近くの格子を 2 つおきにまとめる
        val cells = HashMap<Int, IntArray>(); for (z in 4 until nz - 4) for (y in 4 until ny - 4) for (x in 4 until nx - 4) { val i = (z * ny + y) * nx + x; if (hit[i] < MIN_HIT || f[i] > 0.3f || f[i] < -0.98f || far(i) < BASE_GAP) continue; cells.getOrPut((z / 2 * ny + y / 2) * nx + x / 2) { intArrayOf(i, 0) }[1]++ }
        val id = cells.values.filter { it[1] >= 2 }.map { it[0] }.toIntArray(); val m = id.size; if (m < 60) return emptyList()
        val p = Array(m) { val i = id[it]; doubleArrayOf((i % nx + lo[0] + 0.5) * vox, (i / nx % ny + lo[1] + 0.5) * vox, (i / nx / ny + lo[2] + 0.5) * vox) }; val fd = DoubleArray(m) { far(id[it]) }
        val gr = HashMap<Triple<Int, Int, Int>, IntList>(); fun key(a: DoubleArray) = Triple((a[0] / LINK_M + 1000).toInt(), (a[1] / LINK_M + 1000).toInt(), (a[2] / LINK_M + 1000).toInt())
        for (i in 0 until m) gr.getOrPut(key(p[i])) { IntList() }.add(i)
        fun near(i: Int, g: (Int, Double) -> Unit) { val k = key(p[i]); for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) { val l = gr[Triple(k.first + dx, k.second + dy, k.third + dz)] ?: continue; for (a in 0 until l.size) { val j = l.data[a]; val d = dist(p[i], p[j]); if (j != i && d < LINK_M) g(j, d) } } }
        /** i と j の間に、はっきり空いている所（奥まで見通せた格子）が 1/3 以上あれば、つながっていない */
        fun open(i: Int, j: Int): Boolean { var o = 0; for (k in 1..6) { val t = k / 7.0; val x = Math.floor((p[i][0] + t * (p[j][0] - p[i][0])) / vox).toInt() - lo[0]; val y = Math.floor((p[i][1] + t * (p[j][1] - p[i][1])) / vox).toInt() - lo[1]; val z = Math.floor((p[i][2] + t * (p[j][2] - p[i][2])) / vox).toInt() - lo[2]; val a = (z * ny + y) * nx + x; if (w[a] > 0.9f && f[a] > 0.85f) o++ }; return o >= 2 }
        // 9 mm 以内でつながる塊。小さい塊（25 点未満）は行き先にしない
        val lab = IntArray(m) { -1 }; val cnt = ArrayList<Int>(); for (s in 0 until m) { if (lab[s] >= 0) continue; val q = arrayListOf(s); lab[s] = cnt.size; var h = 0; while (h < q.size) near(q[h++]) { j, d -> if (d < 0.009 && lab[j] < 0) { lab[j] = cnt.size; q += j } }; cnt += q.size }
        val mn = cnt.indices.maxByOrNull { cnt[it] }!!; if (cnt[mn] < 60) return emptyList(); val fm = (0 until m).filter { lab[it] == mn }.minOf { fd[it] }; val got = BooleanArray(m); var src = (0 until m).filter { lab[it] == mn && fd[it] < fm + 0.004 }; val out = ArrayList<Bone>()
        for (it in 0 until MAX_BONES + 2) { if (out.size >= MAX_BONES) break; val D = DoubleArray(m) { 1e9 }; val pv = IntArray(m) { -1 }; val pq = PriorityQueue<Pair<Double, Int>>(compareBy { it.first }); for (s in src) { D[s] = 0.0; pq += 0.0 to s }
            while (pq.isNotEmpty()) { val (d, i) = pq.poll()!!; if (d > D[i]) continue; near(i) { j, l -> if (l > 0.009 && D[j] > d + l && open(i, j)) return@near; val g = max(0.0, l - 0.007) / 0.007; val c = d + l * (1 + g * g); if (c < D[j]) { D[j] = c; pv[j] = i; pq += c to j } } }
            val e = (0 until m).filter { cnt[lab[it]] >= 25 && !got[it] && D[it] < 1e8 && fd[it] > 0.03 }.maxByOrNull { D[it] } ?: break; if (D[e] < 0.025) break
            val path = arrayListOf(e); while (pv[path.last()] >= 0) path += pv[path.last()]; var r = resample(path.reversed().map { p[it].copyOf() })
            repeat(12) { val q = r.map { it.copyOf() }; for (k in r.indices) { val t = tan(r, k); val b1 = ScanSurf.unit(ScanSurf.crossD(t, if (abs(t[1]) < 0.9) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(1.0, 0.0, 0.0))); val b2 = ScanSurf.crossD(t, b1); val A = ArrayList<Double>(); val B = ArrayList<Double>()
                    for (x in p) { val d = DoubleArray(3) { x[it] - r[k][it] }; if (abs(dot(d, t)) > 0.006 || dot(d, d) > 0.026 * 0.026) continue; val a = dot(d, b1); val b = dot(d, b2); if (a * a + b * b < 0.024 * 0.024) { A += a; B += b } }
                    if (A.size > 3) { A.sort(); B.sort(); fun mid(l: List<Double>) = (l[(l.size * 0.08).toInt()] + l[min(l.size - 1, (l.size * 0.92).toInt())]) / 2
                        val a = mid(A); val b = mid(B); for (j in 0..2) q[k][j] += a * b1[j] + b * b2[j] } }
                r = resample(q.indices.map { k -> if (k == 0 || k == q.size - 1) q[k] else DoubleArray(3) { (q[k - 1][it] + 2 * q[k][it] + q[k + 1][it]) / 4 } }) }
            // 太さ：いちばん近い節ごとの、点までの距離の中央値
            val ds = List(r.size) { ArrayList<Double>() }; val nn = IntArray(m); val nd = DoubleArray(m); for (i in 0 until m) { var b = 0; var bd = 1e9; for (k in r.indices) { val d = dist(p[i], r[k]); if (d < bd) { bd = d; b = k } }; nn[i] = b; nd[i] = bd; if (bd < 0.026) ds[b] += bd }
            val raw = DoubleArray(r.size) { if (ds[it].size > 2) { ds[it].sort(); ds[it][ds[it].size * 2 / 5] } else -1.0 }; val rad = DoubleArray(r.size) { k -> val l = ArrayList<Double>(); var g = 2; while (l.size < 3 && g < r.size + 3) { l.clear(); for (j in max(0, k - g)..min(r.size - 1, k + g)) if (raw[j] > 0) l += raw[j]; g++ }; l.sort(); (if (l.isEmpty()) 0.004 else l[l.size / 2]).coerceIn(0.002, 0.024) }
            var fresh = 0; for (i in 0 until m) if (nd[i] < max(rad[nn[i]] * 1.7, 0.012) && !got[i]) { got[i] = true; if (cnt[lab[i]] >= 25) fresh++ }; src = (0 until m).filter { got[it] }; if (fresh < 15) continue
            // 始まり（最初の骨だけ）は、管の向きを優先して、近い土台（信頼できる元の面、無ければ固まり）まで延ばす
            var q: List<DoubleArray> = r; var rr = rad; if (out.isEmpty() && r.size > 4) { val tg = r[min(5, r.size - 1)].let { a -> ScanSurf.unit(DoubleArray(3) { r[0][it] - a[it] + 1e-12 }) }; var b = 1e9; var g = r[0]; for (pass in 0..1) if (b == 1e9) for (z in 0 until nz) for (y in 0 until ny) for (x in 0 until nx) { val i = (z * ny + y) * nx + x; if (if (pass == 0) dt[i] > 1f else far0[i] > cr) continue; val c = doubleArrayOf((x + lo[0] + 0.5) * vox, (y + lo[1] + 0.5) * vox, (z + lo[2] + 0.5) * vox); val e = DoubleArray(3) { c[it] - r[0][it] }; val d0 = sqrt(dot(e, e)); if (d0 > 0.08) continue; val d = d0 * (2.5 - 1.5 * dot(e, tg) / max(d0, 1e-6)); if (d < b) { b = d; g = c } }
                q = listOf(g) + r; rr = doubleArrayOf(rad[0]) + rad }
            out += Bone(q, rr); log.append("骨組み ${out.size}：長さ %.0f mm 太さ %s mm 元 %.3f %.3f %.3f（土台 %.3f %.3f %.3f） 先 %.3f %.3f %.3f\n".format(r.zipWithNext { a, b -> dist(a, b) }.sum() * 1000, rad.filterIndexed { i, _ -> i % 4 == 0 }.joinToString("/") { "%.0f".format(it * 2000) }, r[0][0], r[0][1], r[0][2], q[0][0], q[0][1], q[0][2], r.last()[0], r.last()[1], r.last()[2])) }
        return out }

    private fun tan(r: List<DoubleArray>, k: Int): DoubleArray { val a = r[max(0, k - 1)]; val b = r[min(r.size - 1, k + 1)]; return ScanSurf.unit(DoubleArray(3) { b[it] - a[it] + 1e-12 }) }
    /** 6 mm 間隔に並べ直す */
    private fun resample(r: List<DoubleArray>): List<DoubleArray> { val s = DoubleArray(r.size); for (i in 1 until r.size) s[i] = s[i - 1] + dist(r[i], r[i - 1]); val m = max(3, (s.last() / 0.006).toInt() + 1); var j = 0
        return (0 until m).map { val u = s.last() * it / (m - 1); while (j < r.size - 2 && s[j + 1] < u) j++; val t = if (s[j + 1] - s[j] < 1e-9) 0.0 else ((u - s[j]) / (s[j + 1] - s[j])).coerceIn(0.0, 1.0); DoubleArray(3) { k -> r[j][k] + t * (r[j + 1][k] - r[j][k]) } } }

    /** いちばん近い on の升までの距離（格子の数）。3 軸に分けた放物線の下包絡 */
    fun edt(on: BooleanArray, n: IntArray): FloatArray { val d = FloatArray(on.size) { if (on[it]) 0f else 1e10f }; val st = intArrayOf(1, n[0], n[0] * n[1]); val mx = n.max(); val f = FloatArray(mx); val v = IntArray(mx); val z = FloatArray(mx + 1)
        for (ax in 0..2) { val a = (ax + 1) % 3; val b = (ax + 2) % 3; val l = n[ax]; for (i in 0 until n[a]) for (j in 0 until n[b]) { val o = i * st[a] + j * st[b]; for (q in 0 until l) f[q] = d[o + q * st[ax]]; var k = 0; v[0] = 0; z[0] = -1e20f; z[1] = 1e20f
            for (q in 1 until l) { var s: Float; while (true) { val r = v[k]; s = ((f[q] + q * q) - (f[r] + r * r)) / (2 * q - 2 * r); if (s <= z[k] && k > 0) k-- else break }; if (s <= z[k]) s = z[k]; k++; v[k] = q; z[k] = s; z[k + 1] = 1e20f }
            k = 0; for (q in 0 until l) { while (z[k + 1] < q) k++; d[o + q * st[ax]] = (q - v[k]) * (q - v[k]).toFloat() + f[v[k]] } } }
        for (i in d.indices) d[i] = sqrt(d[i]); return d }
    private fun dist(a: DoubleArray, b: DoubleArray) = sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]))
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}
