package com.myfilmcamera.scan3d

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.125.0：積み上げた面から、囲った箱の中心にある物だけを選ぶ。画素の照合がよく効くようになり、まわりの砂利・看板まで面になったため
 * （それまでは拾い漏れのおかげで岩だけが残っていた）。床のでこぼこより上にある面をつながりで分け、中心の塊と、そのすぐ近くの塊を残す
 */
internal object ScanObject {
    private const val GAP = 2; private const val SKIRT = 3; private const val MIN_VOX = 200

    /** 床のでこぼこの高さ [m]：床の近くの点の散らばりから。平らな机なら 6 mm */
    fun rough(pts: FloatArray?, floorY: Float): Float { val d = ArrayList<Float>(); if (pts != null) for (i in 0 until pts.size / 3) { val e = abs(pts[i * 3 + 1] - floorY); if (e < 0.04f) d += e }; if (d.size < 50) return 0.006f; d.sort(); return (3.7f * d[d.size / 2]).coerceIn(0.006f, 0.03f) }

    /** other：まわりの物の升、surf：面を残す升、body：中身になりうる升（物の真上から見た範囲の、物の上端より下）。どちらも t の範囲 lo・n の並び */
    class Keep(val surf: BooleanArray, val body: BooleanArray, val other: BooleanArray) {
        /** まわりの物の面。貼る写真を選ぶとき、物の手前にあって隠している所を除くのに使う。無ければ null */
        fun others(t: Tsdf, lo: IntArray, n: IntArray): Mesh? { val m = SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT); val p = m.positions; val v = t.voxel
            val hit = BooleanArray(m.vertexCount) { q -> var r = false; val x = Math.round(p[q * 3] / v) - lo[0]; val y = Math.round(p[q * 3 + 1] / v) - lo[1]; val z = Math.round(p[q * 3 + 2] / v) - lo[2]
                for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) { val a = x + dx; val b = y + dy; val c = z + dz; if (a >= 0 && b >= 0 && c >= 0 && a < n[0] && b < n[1] && c < n[2] && other[(c * n[1] + b) * n[0] + a]) r = true }; r }
            val f = ArrayList<Int>(); for (q in 0 until m.triangleCount) if ((0..2).all { hit[m.indices[q * 3 + it]] }) for (k in 0..2) f += m.indices[q * 3 + k]; if (f.size < 30) return null
            return ScanSimplify.run(Mesh(p, m.normals, m.colors, m.weights, f.toIntArray()), 4000) }
    }
    /** 物が見つからなければ null */
    fun mask(t: Tsdf, lo: IntArray, n: IntArray, focus: FloatArray, size: Float, floorY: Float, rough: Float, log: StringBuilder): Keep? {
        val nx = n[0]; val ny = n[1]; val nz = n[2]; val v = t.voxel; val y0 = Math.ceil(((floorY + rough) / v).toDouble()).toInt() - lo[1]; val on = BooleanArray(nx * ny * nz)
        for (z in 0 until nz) for (y in max(0, y0) until ny) for (x in 0 until nx) t.find(x + lo[0], y + lo[1], z + lo[2])?.let { b -> val l = t.local(x + lo[0], y + lo[1], z + lo[2]); if (b.weight[l] >= ScanParams.EXTRACT_MIN_WEIGHT && abs(b.dist[l]) < 0.5f) on[(z * ny + y) * nx + x] = true }
        class Part(val id: Int) { var k = 0; var cx = 0.0; var cz = 0.0; var core = 0; var y1 = 0 }
        val lab = IntArray(on.size); val q = IntArray(on.size); val parts = ArrayList<Part>(); val r = 0.3 * size
        for (s in on.indices) { if (!on[s] || lab[s] != 0) continue; val p = Part(parts.size + 1); var h = 0; var e = 0; q[e++] = s; lab[s] = p.id
            while (h < e) { val i = q[h++]; val x = i % nx; val y = i / nx % ny; val z = i / (nx * ny); val wx = (x + lo[0]) * v - focus[0]; val wz = (z + lo[2]) * v - focus[2]; p.k++; p.cx += wx; p.cz += wz; p.y1 = max(p.y1, y); if (wx * wx + wz * wz < r * r) p.core++
                for (dz in -GAP..GAP) for (dy in -GAP..GAP) for (dx in -GAP..GAP) { val a = x + dx; val b = y + dy; val c = z + dz; if (a < 0 || b < 0 || c < 0 || a >= nx || b >= ny || c >= nz) continue; val j = (c * ny + b) * nx + a; if (on[j] && lab[j] == 0) { lab[j] = p.id; q[e++] = j } } }
            parts += p }
        val main = parts.maxByOrNull { it.core } ?: return null
        if (main.core < MIN_VOX) { log.append("物の選び出し：中心に物が見つからない\n"); return null }
        // 物の別の面（黒い物は面ごとに塊が分かれる）：重心が中心の近くにある塊も
        val mine = BooleanArray(parts.size + 1); for (p in parts) if (p === main || p.core > p.k / 2) mine[p.id] = true
        val rest = parts.filter { !mine[it.id] }; log.append("物の選び出し：物 ${parts.filter { mine[it.id] }.sumOf { it.k }} 升、まわりの物 ${rest.size} 個 ${rest.sumOf { it.k }} 升を除く（床のでこぼこ %.0f mm）\n".format(rough * 1000))
        // 真上から見た範囲：物の升のある柱と、その上端。床のでこぼこより下は、物の根元の柱のまわりだけ残す
        val top = IntArray(nx * nz) { -1 }; val foot = BooleanArray(nx * nz)
        for (i in on.indices) if (lab[i] != 0 && mine[lab[i]]) { val y = i / nx % ny; val c = i / (nx * ny) * nx + i % nx; top[c] = max(top[c], y); if (y < max(0, y0) + FOOT) foot[c] = true }
        fun <T> near(x: Int, z: Int, r: Int, f: (Int) -> T?): T? { for (dz in -r..r) for (dx in -r..r) { val a = x + dx; val c = z + dz; if (a >= 0 && c >= 0 && a < nx && c < nz) f(c * nx + a)?.let { return it } }; return null }
        val up = IntArray(nx * nz) { c -> var m = -1; near<Unit>(c % nx, c / nx, SKIRT) { j -> m = max(m, top[j]); null }; m }; val low = BooleanArray(nx * nz) { c -> near(c % nx, c / nx, SKIRT) { j -> if (foot[j]) true else null } == true }
        // 面は符号つきの距離の帯（±TRUNC_VOXELS）ごと残す：縦・横・奥に順に広げる
        var g = BooleanArray(on.size) { lab[it] != 0 && mine[lab[it]] }; val b = ScanParams.TRUNC_VOXELS.toInt() + 1
        for ((st, len) in listOf(1 to nx, nx to ny, nx * ny to nz)) { val o = BooleanArray(g.size); for (i in g.indices) { if (!g[i]) continue; val p = i / st % len; for (d in max(-b, -p)..min(b, len - 1 - p)) o[i + d * st] = true }; g = o }
        val body = BooleanArray(on.size) { i -> val y = i / nx % ny; val c = i / (nx * ny) * nx + i % nx; y <= up[c] + SKIRT && up[c] >= 0 && (y >= y0 || low[c]) }
        for (i in g.indices) if (i / nx % ny < y0) g[i] = low[i / (nx * ny) * nx + i % nx]
        return Keep(g, body, BooleanArray(on.size) { lab[it] != 0 && !mine[lab[it]] })
    }
    private const val FOOT = 6
}
