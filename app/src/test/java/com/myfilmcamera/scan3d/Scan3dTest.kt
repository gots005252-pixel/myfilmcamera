package com.myfilmcamera.scan3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 3D スキャンの純 Kotlin の部分を、合成した深度で確かめる。数値は注釈（println）にも出す。
 * 深度は ARCore の深度に近い 160×120、焦点距離 130 px（横の画角 約 63°）。
 */
class Scan3dTest {
    private val k = Intrinsics(130f, 130f, 80f, 60f, 160, 120)
    private val center = floatArrayOf(0f, 0.2f, 0f)
    private val r = 0.2f

    /** 球を pose から見た深度（球に当たらない画素は 0）。noise は標準偏差 [m] */
    private fun sphereDepth(pose: Pose, noise: Float = 0f, rnd: Random? = null, colorOut: IntArray? = null): FloatArray {
        val d = FloatArray(k.width * k.height)
        val o = pose.t; val dir = FloatArray(3)
        for (v in 0 until k.height) for (u in 0 until k.width) {
            val rx = (u + k.centerOffset - k.cx) / k.fx; val ry = (v + k.centerOffset - k.cy) / k.fy
            pose.toWorld(rx, ry, 1f, dir)
            val dx = dir[0] - o[0]; val dy = dir[1] - o[1]; val dz = dir[2] - o[2] // z=1 の点への向き
            val ox = o[0] - center[0]; val oy = o[1] - center[1]; val oz = o[2] - center[2]
            val a = dx * dx + dy * dy + dz * dz; val b = 2 * (ox * dx + oy * dy + oz * dz); val c = ox * ox + oy * oy + oz * oz - r * r
            val disc = b * b - 4 * a * c
            if (disc < 0) continue
            val s = (-b - sqrt(disc)) / (2 * a) // z=1 で 1 なので s がそのまま z
            if (s <= 0) continue
            d[v * k.width + u] = s + if (rnd != null) (rnd.nextGaussian() * noise).toFloat() else 0f
            if (colorOut != null) {
                val py = o[1] + dy * s
                colorOut[v * k.width + u] = if (py > center[1]) 0xD04020 else 0x2040D0 // 上半分は赤、下半分は青
            }
        }
        return d
    }

    /** 球のまわり 2 段（高さ 0.2・0.5 m、半径 0.8 m）から 36 枚 */
    private fun views(): List<Pose> {
        val out = ArrayList<Pose>()
        for ((h, n) in listOf(0.2f to 24, 0.55f to 12)) for (i in 0 until n) {
            val a = 2 * PI * i / n
            out += Pose.lookAt(floatArrayOf((0.8 * sin(a)).toFloat(), h, (0.8 * cos(a)).toFloat()), center)
        }
        return out
    }

    private fun meanRadialError(m: Mesh): Float {
        var s = 0.0
        for (v in 0 until m.vertexCount) {
            val x = m.positions[v * 3] - center[0]; val y = m.positions[v * 3 + 1] - center[1]; val z = m.positions[v * 3 + 2] - center[2]
            s += abs(sqrt(x * x + y * y + z * z) - r)
        }
        return (s / m.vertexCount).toFloat()
    }

    @Test fun sphereWithoutNoise() {
        val t = Tsdf(ScanParams.OBJECT, center, 0.6f)
        assertEquals(0.003f, t.voxel, 1e-6f) // 0.6/256 = 2.3 mm → 下限 3 mm
        for (p in views()) t.integrate(sphereDepth(p), null, k, p)
        val m = SurfaceNets.extract(t)
        val err = meanRadialError(m)
        println("sphere clean: voxels=${t.voxelCount} verts=${m.vertexCount} tris=${m.triangleCount} meanErr=${err * 1000} mm (voxel ${t.voxel * 1000} mm)")
        assertTrue(m.triangleCount > 1000)
        assertTrue("mean error $err", err < 0.5f * t.voxel)
    }

    @Test fun sphereWithNoiseAveragesOut() {
        val rnd = Random(1)
        val t = Tsdf(ScanParams.OBJECT, center, 0.6f)
        for (p in views()) t.integrate(sphereDepth(p, 0.005f, rnd), null, k, p)
        val err = meanRadialError(SurfaceNets.extract(t))
        println("sphere noise 5 mm: meanErr=${err * 1000} mm")
        assertTrue("mean error $err", err < 0.5f * t.voxel) // 5 mm の揺れでも積み上げで 2 mm 未満
    }

    @Test fun normalsPointOutAndColorsFollowSurface() {
        val t = Tsdf(ScanParams.OBJECT, center, 0.6f)
        for (p in views()) {
            val col = IntArray(k.width * k.height)
            val d = sphereDepth(p, colorOut = col)
            t.integrate(d, null, k, p, col, k)
        }
        val m = SurfaceNets.extract(t)
        var out = 0; var redTop = 0; var top = 0
        for (v in 0 until m.vertexCount) {
            val x = m.positions[v * 3] - center[0]; val y = m.positions[v * 3 + 1] - center[1]; val z = m.positions[v * 3 + 2] - center[2]
            if (x * m.normals[v * 3] + y * m.normals[v * 3 + 1] + z * m.normals[v * 3 + 2] > 0) out++
            if (y > 0.05f) { top++; if ((m.colors[v] shr 16) and 255 > 150) redTop++ }
        }
        // 三角形の向き：面の法線が外向き
        var faceOut = 0
        for (tIdx in 0 until m.triangleCount) {
            val a = m.indices[tIdx * 3]; val b = m.indices[tIdx * 3 + 1]; val c = m.indices[tIdx * 3 + 2]
            val p = m.positions
            val ux = p[b * 3] - p[a * 3]; val uy = p[b * 3 + 1] - p[a * 3 + 1]; val uz = p[b * 3 + 2] - p[a * 3 + 2]
            val vx = p[c * 3] - p[a * 3]; val vy = p[c * 3 + 1] - p[a * 3 + 1]; val vz = p[c * 3 + 2] - p[a * 3 + 2]
            val fx = uy * vz - uz * vy; val fy = uz * vx - ux * vz; val fz = ux * vy - uy * vx
            if (fx * (p[a * 3] - center[0]) + fy * (p[a * 3 + 1] - center[1]) + fz * (p[a * 3 + 2] - center[2]) > 0) faceOut++
        }
        println("normals out ${out}/${m.vertexCount}, faces out $faceOut/${m.triangleCount}, red on top $redTop/$top")
        assertTrue(out > 0.99 * m.vertexCount)
        assertTrue(faceOut > 0.99 * m.triangleCount)
        assertTrue(redTop > 0.95 * top)
    }

    @Test fun flyingPixelsAtEdgesAreDropped() {
        val t = Tsdf(ScanParams.OBJECT, center, 0.6f)
        val p = views()[0]
        val d = sphereDepth(p)
        // 球の縁の外側に背景（2 m）を置く：縁の画素は飛びが大きいので重み 0
        for (i in d.indices) if (d[i] == 0f) d[i] = 2.0f
        val w = t.weightMap(d, null, k)
        var edgeKept = 0
        for (v in 1 until k.height - 1) for (u in 1 until k.width - 1) {
            val i = v * k.width + u
            val isEdge = (d[i] < 1.5f) && (d[i - 1] > 1.5f || d[i + 1] > 1.5f || d[i - k.width] > 1.5f || d[i + k.width] > 1.5f)
            if (isEdge && w[i] > 0f) edgeKept++
        }
        assertEquals(0, edgeKept)
    }

    @Test fun onlyInsideBoxAndCapIsRespected() {
        val small = ScanParams.OBJECT.copy(maxVoxels = 20 * Tsdf.N3)
        val t = Tsdf(small, center, 0.6f)
        for (p in views()) t.integrate(sphereDepth(p), null, k, p)
        assertTrue(t.full)
        assertTrue(t.voxelCount <= small.maxVoxels)
        val far = Tsdf(ScanParams.OBJECT, floatArrayOf(3f, 0f, 3f), 0.3f) // 球は箱の外
        for (p in views()) far.integrate(sphereDepth(p), null, k, p)
        assertEquals(0, far.voxelCount)
        assertFalse(far.full)
    }

    @Test fun blurLimitMatchesSpec() {
        val w = ScanGuide.maxOmega(2f, 1f / 60, 500f)
        println("max omega ${w} rad/s = ${w * 180 / PI} deg/s")
        assertEquals(0.24f, w, 0.001f)
        assertEquals(2f, ScanGuide.blurPx(w, 1f / 60, 500f), 1e-4f)
    }

    @Test fun gravityAngleAndKeyframes() {
        val a = 1.0 * PI / 180
        assertEquals(1f, ScanGuide.angleDeg(floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, (9.81 * cos(a)).toFloat(), (9.81 * sin(a)).toFloat())), 0.01f)
        val sel = ScanGuide.KeyframeSelector(ScanParams.OBJECT)
        val p0 = Pose.lookAt(floatArrayOf(0f, 0.3f, 0.8f), center)
        val near = Pose.lookAt(floatArrayOf(0.01f, 0.3f, 0.8f), center)
        val moved = Pose.lookAt(floatArrayOf(0.05f, 0.3f, 0.8f), center)
        assertEquals(ScanGuide.Verdict.NOT_TRACKING, sel.accept(p0, false, 0f, 0f))
        assertEquals(ScanGuide.Verdict.BLUR, sel.accept(p0, true, 3f, 0f))
        assertEquals(ScanGuide.Verdict.GRAVITY, sel.accept(p0, true, 1f, 5f))
        assertEquals(ScanGuide.Verdict.OK, sel.accept(p0, true, 1f, 1f))
        assertEquals(ScanGuide.Verdict.TOO_CLOSE, sel.accept(near, true, 1f, 1f))
        assertEquals(ScanGuide.Verdict.OK, sel.accept(moved, true, 1f, 1f))
        assertEquals(2, sel.accepted)
    }

    @Test fun coverageGrid() {
        val cov = ScanGuide.Coverage(center)
        // 方位の区切り（30° ごと）から 7.5° ずらして置く
        for ((h, n) in listOf(0.2f to 24, 0.55f to 12)) for (i in 0 until n) {
            val a = 2 * PI * i / n + PI / 24
            cov.mark(floatArrayOf((0.8 * sin(a)).toFloat(), h, (0.8 * cos(a)).toFloat()))
        }
        println("coverage ${cov.filled()} / ${cov.cells.size}")
        assertEquals(24, cov.filled()) // 2 段 × 12 方位
        assertEquals(-1, cov.cell(floatArrayOf(0f, -1f, 0.2f))) // 真下から見上げる向きは数えない
    }

    @Test fun poseFromArCoreConvention() {
        // ARCore の単位回転（カメラは −Z を向く）は、CV の約束では z が世界の −Z
        val p = Pose.fromGl(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), floatArrayOf(0f, 0f, 0f))
        val f = p.forward()
        assertEquals(-1f, f[2], 1e-6f)
        val o = FloatArray(3); p.toWorld(0f, -1f, 0f, o) // 画像の上（y 負）は世界の上
        assertEquals(1f, o[1], 1e-6f)
    }

    @Test fun glbAndPlyAreWellFormed() {
        val t = Tsdf(ScanParams.OBJECT, center, 0.6f)
        for (p in views()) t.integrate(sphereDepth(p), null, k, p)
        val m = SurfaceNets.extract(t)
        val bytes = ScanExport.glbBytes(m, t.origin())
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x46546C67, b.getInt(0))
        assertEquals(2, b.getInt(4))
        assertEquals(bytes.size, b.getInt(8))
        val jl = b.getInt(12)
        assertEquals(0x4E4F534A, b.getInt(16))
        assertEquals(0, jl % 4)
        val json = String(bytes, 20, jl, Charsets.UTF_8)
        val binLen = b.getInt(20 + jl)
        assertEquals(0x004E4942, b.getInt(24 + jl))
        assertEquals(bytes.size, 28 + jl + binLen)
        assertTrue(json.contains("\"byteLength\":$binLen}"))
        assertTrue(json.contains("\"count\":${m.vertexCount},\"type\":\"VEC3\",\"min\""))
        // 原点は箱の底の中心：球の底（y = 0）が 0 付近
        val minY = json.substringAfter("\"min\":[").substringBefore("]").split(",")[1].toFloat()
        println("glb ${bytes.size} bytes, min y $minY")
        assertTrue(abs(minY - 0.1f) < 0.04f) // 箱の底は 0.2−0.3=−0.1 → 球の底 0.0 は +0.1

        val ply = ByteArrayOutputStream().also { ScanExport.writePly(m, t.origin(), it) }.toByteArray()
        val head = String(ply, 0, 400, Charsets.US_ASCII)
        val hl = head.indexOf("end_header\n") + "end_header\n".length
        assertEquals(hl + m.vertexCount * 31, ply.size)

        val meta = ScanExport.metaJson(ScanMeta("0.55.0", ScanTarget.OBJECT, center, t.boxSize, t.voxel, k, null,
            listOf(FrameRecord(1L, views()[0], floatArrayOf(0f, 9.81f, 0f), 1f / 60, 0.5f, 0.3f))))
        assertTrue(meta.contains("\"frames\": [\n    {\"i\": 0"))
    }

    /** v0.61.0：Kotlin の SIFT と線の近くの照合。横に 2 cm 動いた写真（1 m 先の面）で、点が 10 px ずれて対応する */
    @Test fun siftGuidedMatch() {
        val w = 1280; val h = 720; val rnd = Random(3)
        val blobs = List(600) { floatArrayOf(rnd.nextFloat() * (w + 40) - 20, rnd.nextFloat() * h, 2f + rnd.nextFloat() * 6f, rnd.nextFloat()) }
        fun img(shift: Float) = IntArray(w * h) { p ->
            val x = (p % w) + shift; val y = (p / w).toFloat()
            var v = 0.5f
            for (b in blobs) { val dx = x - b[0]; val dy = y - b[1]; if (abs(dx) < 4 * b[2] && abs(dy) < 4 * b[2]) v += (b[3] - 0.5f) * kotlin.math.exp(-(dx * dx + dy * dy) / (2 * b[2] * b[2])) }
            val g = (v.coerceIn(0f, 1f) * 255).toInt(); (0xFF shl 24) or (g shl 16) or (g shl 8) or g
        }
        val fa = ScanMatch.extract(img(0f), w, h); val fb = ScanMatch.extract(img(10f), w, h)
        assertTrue("features ${fa.count}", fa.count > 300)
        val id = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        val pairs = ScanMatch.match(listOf(fa, fb), listOf(0 to 1), listOf(id, id), listOf(floatArrayOf(0f, 0f, 0f), floatArrayOf(0.02f, 0f, 0f)),
            doubleArrayOf(500.0, 500.0, 639.5, 359.5), listOf(floatArrayOf(0.5f, 1.5f), floatArrayOf(0.5f, 1.5f)), 2) { _, _ -> }
        assertEquals(1, pairs.size)
        val m = pairs[0].m
        val dx = (0 until m.size / 2).map { fb.kp[m[it * 2 + 1] * 2] - fa.kp[m[it * 2] * 2] }.sorted()
        assertTrue("matches ${dx.size}", dx.size > 200)
        assertEquals(-10f, dx[dx.size / 2], 0.3f)
        assertTrue("outliers", dx.count { abs(it + 10f) > 1.5f } < dx.size / 20)
    }

    /** v0.62.0：深度の掃除（小島と縁）と、模様のない平らな面の穴の補完 */
    @Test fun depthCleanAndFill() {
        val w = 80; val h = 60
        val d = FloatArray(w * h) { 0.5f }
        for (y in 10..12) for (x in 10..12) d[y * w + x] = 0.3f          // 9 画素の小島（宙に浮いた点）
        for (y in 30..34) for (x in 40..44) d[y * w + x] = 0f            // 穴
        val removed = ScanStereo.cleanDepth(d, w, h, minPix = 20)
        assertTrue("removed $removed", removed >= 9)
        assertEquals(0f, d[11 * w + 11], 0f)
        // 島のまわりの縁（3% 以上の段差）も消える。穴埋めのために島の所を戻す
        for (i in d.indices) if (d[i] == 0f && !(i / w in 30..34 && i % w in 40..44)) d[i] = 0.5f
        val k = Intrinsics(100f, 100f, 40f, 30f, w, h)
        val img = ScanImg(w, h, FloatArray(w * h) { 100f }, IntArray(w * h) { 0x646464 }, k, Pose(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), floatArrayOf(0f, 0f, 0f)))
        val filled = ScanStereo.fillDepth(img, emptyList(), d, FloatArray(w * h))
        assertEquals(25, filled.count { it })
        assertEquals(0.5f, d[32 * w + 42], 1e-4f)
    }

    /** v0.64.0：輪郭の切り抜き（明るい背景に暗い四角、手がかりは少し大きい四角）で四角が取れる */
    @Test fun silhouetteSegment() {
        val w = 120; val h = 80
        val rgb = IntArray(w * h) { val x = it % w; val y = it / w; if (x in 40..79 && y in 20..59) 0x202020 else 0xC09060 + ((x * 7 + y * 3) % 16) }
        val k = Intrinsics(100f, 100f, 60f, 40f, w, h)
        val im = ScanImg(w, h, FloatArray(w * h), rgb, k, Pose(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), floatArrayOf(0f, 0f, 0f)))
        val init = ByteArray(w * h) { val x = it % w; val y = it / w; if (x in 34..85 && y in 14..65) 1 else 0 }
        val seen = ByteArray(w * h) { val x = it % w; val y = it / w; if (x in 45..74 && y in 25..54) 1 else 0 }
        val m = ScanSil.segment(im, init, seen)
        var wrong = 0
        for (i in m.indices) { val x = i % w; val y = i / w; val truth = x in 40..79 && y in 20..59; if ((m[i].toInt() == 1) != truth) wrong++ }
        assertTrue("wrong $wrong", wrong < 60)
    }

    /** v0.65.0：床の点（模様が多く多い）と物の天面の点（少ない）が混じっても、床の高さを取る。箱は床より下まで広がる */
    @Test fun floorFromPoints() {
        val rnd = Random(3); val pts = ArrayList<Float>()
        repeat(800) { val a = rnd.nextDouble() * 2 * PI; val r = 0.15 + rnd.nextDouble() * 0.3
            pts += (r * cos(a)).toFloat(); pts += (-0.033 + rnd.nextGaussian() * 0.0015).toFloat(); pts += (r * sin(a)).toFloat() }
        repeat(150) { pts += (rnd.nextFloat() - 0.5f) * 0.15f; pts += 0.14f + (rnd.nextGaussian() * 0.001).toFloat(); pts += (rnd.nextFloat() - 0.5f) * 0.15f }
        val f = ScanFloor.estimate(pts.toFloatArray(), floatArrayOf(0f, 0.139f, 0f), 0.29f, 0f)!!
        println(f.log)
        assertEquals(-0.033f, f.y, 0.002f)
        val (c, s) = ScanFloor.grownBox(floatArrayOf(0f, 0.139f, 0f), 0.29f, f.y, 0.006f)
        assertEquals(f.y - 0.006f, c[1] - s / 2, 1e-4f)
        assertEquals(0.139f + 0.145f, c[1] + s / 2, 1e-4f)
        assertTrue(ScanFloor.estimate(FloatArray(30) { 0f }, floatArrayOf(0f, 0f, 0f), 0.29f, 0f) == null)
    }

    /** v0.66.0：GrabCut（ScanCut）が、手がかりより大きくずれた四角でも、色の違う四角をほぼ正しく切り抜く。最小カットの流れが合う */
    @Test fun grabCutSquare() {
        val w = 160; val h = 120; val rnd = Random(5)
        val rgb = IntArray(w * h) { val x = it % w; val y = it / w
            if (x in 50..109 && y in 30..89) { val v = 30 + rnd.nextInt(12); (v shl 16) or (v shl 8) or v }
            else { val r = 190 + rnd.nextInt(30); val g = 140 + rnd.nextInt(20); (r shl 16) or (g shl 8) or 90 } }
        // 手がかり：上に 12 px はみ出し、右が 6 px 足りない
        val mask = ByteArray(w * h) { val x = it % w; val y = it / w
            when { x in 60..95 && y in 30..80 -> ScanCut.FGD; x in 50..103 && y in 18..89 -> ScanCut.PR_FGD; x in 35..120 && y in 5..105 -> ScanCut.PR_BGD; else -> ScanCut.BGD }.toByte() }
        assertTrue(ScanCut.run(rgb, w, h, mask))
        var wrong = 0
        for (i in mask.indices) { val x = i % w; val y = i / w; val truth = x in 50..109 && y in 30..89; val f = mask[i].toInt() == ScanCut.FGD || mask[i].toInt() == ScanCut.PR_FGD
            if (f != truth && x in 35..120 && y in 5..105) wrong++ }
        println("grabCut wrong $wrong")
        assertTrue("wrong $wrong", wrong < 40) // 手がかりの外（右の 6 列）は BGD なので取れない：6×60 = 360 のうち…
    }

    /** 最小カットの値が既知の小さなグラフで合う（s→0→1→t の直列と並列） */
    @Test fun maxFlowSmall() {
        val g = ScanCut.Graph(3, 8)
        g.addTerm(0, 5.0, 0.0); g.addTerm(1, 0.0, 0.0); g.addTerm(2, 0.0, 4.0)
        g.addEdges(0, 1, 3.0, 0.0); g.addEdges(1, 2, 2.0, 0.0); g.addEdges(0, 2, 1.0, 0.0)
        assertEquals(3.0, g.maxFlow(), 1e-9)
        assertTrue(g.inSource(0)); assertFalse(g.inSource(2))
    }

    /** v0.67.0：球の面を 500 三角形に減らしても、頂点が球の上に残る（半径の誤差 5% 以内）。PNG の頭が正しい */
    @Test fun simplifySphereAndPng() {
        val n = 40; val pos = ArrayList<Float>(); val idx = ArrayList<Int>()
        for (i in 0..n) for (j in 0 until n) { val th = PI * i / n; val ph = 2 * PI * j / n
            pos += (sin(th) * cos(ph)).toFloat() * 0.1f; pos += cos(th).toFloat() * 0.1f; pos += (sin(th) * sin(ph)).toFloat() * 0.1f }
        // 極は同じ点が並ぶので、帯の四角形を 2 枚に分ける（縮約で極は自然に縮む）
        for (i in 0 until n) for (j in 0 until n) { val a = i * n + j; val b = i * n + (j + 1) % n; val c = (i + 1) * n + j; val d = (i + 1) * n + (j + 1) % n
            if (i > 0) { idx += a; idx += c; idx += b }; if (i < n - 1) { idx += b; idx += c; idx += d } }
        val nv = pos.size / 3
        // 極の重複点を 1 つにまとめる
        val remap = IntArray(nv) { when { it < n -> 0; it >= n * n -> n * n; else -> it } }
        val m = Mesh(pos.toFloatArray(), FloatArray(nv * 3), IntArray(nv), FloatArray(nv), idx.map { remap[it] }.toIntArray())
        val s = ScanSimplify.run(m, 500)
        println("simplify ${m.triangleCount} -> ${s.triangleCount}")
        assertTrue(s.triangleCount <= 520)
        for (v in 0 until s.vertexCount) { val r = sqrt(s.positions[v * 3] * s.positions[v * 3] + s.positions[v * 3 + 1] * s.positions[v * 3 + 1] + s.positions[v * 3 + 2] * s.positions[v * 3 + 2]); assertEquals(0.1f, r, 0.005f) }
        val png = ScanTexture.encodePng(IntArray(16) { 0xFF0000 }, 4, 4)
        assertEquals(0x89.toByte(), png[0]); assertEquals('P'.code.toByte(), png[1])
        // IDAT を戻すと、各行が「0（フィルタなし）, FF 00 00 ×4」
        val bb = ByteBuffer.wrap(png); var o = 8; var raw = ByteArray(0)
        while (o < png.size) { val len = bb.getInt(o); val type = String(png, o + 4, 4); if (type == "IDAT") raw = png.copyOfRange(o + 8, o + 8 + len); o += 12 + len }
        val inf = java.util.zip.Inflater(); inf.setInput(raw); val out = ByteArray(13 * 4); assertEquals(52, inf.inflate(out))
        assertEquals(0, out[0].toInt()); assertEquals(0xFF.toByte(), out[1]); assertEquals(0, out[2].toInt())
    }

    /** v0.68.0：写真の選び方は升目が偏らない（1 つの升目に 100 枚、他の 5 升目に 2 枚ずつ → 10 枚選ぶと 6 升目すべてから） */
    @Test fun balancedSelection() {
        val cells = IntArray(110) { if (it < 100) 3 else 10 + (it - 100) / 2 }
        val blur = FloatArray(110) { (it % 7).toFloat() }
        val sel = ScanGuide.selectBalanced(cells, blur, 10)
        assertEquals(10, sel.size)
        assertEquals(6, sel.map { cells[it] }.distinct().size)
        assertEquals(0f, blur[sel.first { cells[it] == 3 }], 0f) // 升目の中ではぶれの小さい方から
    }

    /** v0.68.0：露出の違う 3 枚（×1、×1.5、×0.6）の明るさの倍率を、照合した点の色から求める */
    @Test fun photometricGains() {
        val rnd = Random(9); val n = 200
        val base = FloatArray(n * 3) { 40f + rnd.nextFloat() * 120f }
        val f = floatArrayOf(1f, 1.5f, 0.6f)
        val col = f.map { k -> FloatArray(n * 3) { (base[it] * k).coerceAtMost(239f) } }
        val m = IntArray(n * 2) { it / 2 }
        val pairs = listOf(ScanBA.Pair(0, 1, m), ScanBA.Pair(1, 2, m), ScanBA.Pair(0, 2, m))
        val g = ScanPhoto.gains(3, pairs, col)
        val ratio01 = kotlin.math.exp(g[1 * 3] - g[0]); val ratio02 = kotlin.math.exp(g[2 * 3] - g[0])
        println("gain ratios %.3f %.3f".format(ratio01, ratio02))
        assertEquals(1.5f, ratio01, 0.05f); assertEquals(0.6f, ratio02, 0.03f)
    }

    /** v0.111.0：追従。正しい位置では動かさず、途中で跳んだら 2 枚で直し、跳んだ後の写真の記録も直る */
    /** 網（面から 3 mm 奥）のすき間から 28 mm 奥の模様が見える箱の正面。grille=false は網のない普通の模様の面 */
    private fun veil(grille: Boolean): Pair<ScanVeil.Out?, String> {
        val rnd = Random(5); val tex = Array(24) { FloatArray(24) { 50 + 170 * rnd.nextFloat() } }; val fine = Array(120) { FloatArray(120) { 60 + 140 * rnd.nextFloat() } }
        fun smooth(t: Array<FloatArray>, x: Double, y: Double): Double { val n = t.size; val a = ((x / 0.2 + 0.5) * n).coerceIn(0.0, n - 1.01); val b = ((y / 0.2 + 0.5) * n).coerceIn(0.0, n - 1.01); val i = a.toInt(); val j = b.toInt(); val p = a - i; val q = b - j
            return (t[j][i] * (1 - p) + t[j][i + 1] * p) * (1 - q) + (t[j + 1][i] * (1 - p) + t[j + 1][i + 1] * p) * q }
        val w = 640; val h = 640; val k = Intrinsics(1250f, 1250f, 320f, 320f, w, h, 0f)
        val imgs = (0 until 10).map { q -> val az = (q % 5 - 2) * 0.17; val el = if (q < 5) 0.12 else 0.38
            val z = doubleArrayOf(-sin(az) * cos(el), -sin(el), -cos(az) * cos(el)); val c = DoubleArray(3) { -0.45 * z[it] }; val x = ScanSurf.unit(ScanSurf.crossD(z, doubleArrayOf(0.0, 1.0, 0.0))); val y = ScanSurf.crossD(z, x)
            val rgb = IntArray(w * h) { i -> val a = (i % w - 320) / 1250.0; val b = (i / w - 320) / 1250.0; val d = DoubleArray(3) { a * x[it] + b * y[it] + z[it] }
                fun hit(e: Double): Pair<Double, Double> { val t = (e - c[2]) / d[2]; return (c[0] + t * d[0]) to (c[1] + t * d[1]) }
                val (u, v) = hit(0.027); val g = if (!grille) smooth(fine, u, v) else { val m = u * u + v * v < 0.045 * 0.045; val s = 0.004; val r = 0.0006
                    if (m && (abs((u + 1) % s - s / 2) < r || abs((v + 1) % s - s / 2) < r)) 15.0 else if (m) hit(-0.001).let { smooth(tex, it.first, it.second) } else 90.0 }
                val o = g.toInt().coerceIn(0, 255); (255 shl 24) or (o * 0x10101) }
            val pose = Pose(FloatArray(9) { r -> (if (r % 3 == 0) x else if (r % 3 == 1) y else z)[r / 3].toFloat() }, FloatArray(3) { c[it].toFloat() }); ScanImg(w, h, FloatArray(w * h), rgb, k, pose) }
        val v = FloatArray(24) { val i = it / 3; if (it % 3 == 0) (if (i and 1 == 0) -0.065f else 0.065f) else if (it % 3 == 1) (if (i and 2 == 0) -0.065f else 0.065f) else if (i and 4 == 0) -0.12f else 0.03f }
        val f = intArrayOf(0, 2, 1, 1, 2, 3, 4, 5, 6, 5, 7, 6, 0, 1, 4, 1, 5, 4, 2, 6, 3, 3, 6, 7, 0, 4, 2, 2, 4, 6, 1, 3, 5, 3, 7, 5); val log = StringBuilder()
        val m = Mesh(v, FloatArray(24), IntArray(8), FloatArray(8), f); return ScanVeil.run(m, null, ScanVeil.frames(m, listOf(doubleArrayOf(0.0, 0.0, 1.0, -0.03))), imgs.map { it.pose }, { imgs[it] }, 2, log) to log.toString()
    }

    @Test fun veilSeesThroughGrille() {
        val (o, log) = veil(true); assertTrue(log, o != null && o.layers.size == 1); val l = o!!.layers[0]
        // 前半の頂点が手前（網）、後半が奥
        val z = (0 until l.pos.size / 3).map { l.pos[it * 3 + 2] to (l.pos[it * 3] * l.pos[it * 3] + l.pos[it * 3 + 1] * l.pos[it * 3 + 1] < 0.025f * 0.025f) }; val q = z.size / 2
        val front = z.take(q).filter { it.second }.map { it.first }.sorted(); val back = z.drop(q).filter { it.second }.map { it.first }.sorted()
        assertEquals(log, 0.027f, front[front.size / 2], 0.003f); assertEquals(log, -0.001f, back[back.size / 2], 0.004f)
        val hole = l.tex.count { (it ushr 24) == ScanVeil.HOLE }; assertTrue("抜け $hole / ${l.tex.size}", hole in l.tex.size / 8..l.tex.size * 9 / 20)
    }

    /** v0.116.0：縁の切れ端が多くて目標の枚数に届かなくても、形（高さ 40 mm の角柱）をつぶさない */
    @Test fun simplifyKeepsShapeWhenTargetIsOutOfReach() {
        val n = 60; val g = 0.005f; val h = { x: Int, y: Int -> if (x in 20..40 && y in 20..40) 0.04f else 0f }
        val p = FloatArray((n + 1) * (n + 1) * 3) { val v = it / 3; val x = v % (n + 1); val y = v / (n + 1); when (it % 3) { 0 -> x * g; 1 -> h(x, y); else -> y * g } }
        val f = (0 until n * n).flatMap { val a = it / n * (n + 1) + it % n; listOf(a, a + n + 1, a + 1, a + 1, a + n + 1, a + n + 2) }.toIntArray()
        val m = Mesh(p, FloatArray(p.size), IntArray(p.size / 3), FloatArray(p.size / 3), f)
        fun top(r: Mesh) = (0 until r.vertexCount).maxOf { r.positions[it * 3 + 1] }
        val r = ScanSimplify.run(m, 10, 0.002); assertTrue("${r.triangleCount} 枚 高さ ${top(r)}", r.triangleCount < m.triangleCount / 3 && top(r) in 0.036f..0.044f)
    }

    @Test fun veilLeavesPlainSurface() { val (o, log) = veil(false); assertTrue(log, o == null) }

    @Test fun trackFollowsJumpAndStaysStill() {
        val rnd = java.util.Random(3); val c = floatArrayOf(0f, 0.1f, 0f); val n = 500
        val pts = Array(n) { FloatArray(3) { k -> c[k] + (rnd.nextFloat() - 0.5f) * 0.3f } }; val des = LongArray(4 * n) { rnd.nextLong() }
        fun truth(i: Int): Pose { val a = Math.toRadians(4.0 * i); return Pose.lookAt(floatArrayOf((0.5 * Math.sin(a)).toFloat(), 0.3f, (0.5 * Math.cos(a)).toFloat()), c) }
        fun feat(p: Pose): ScanTrack.Feat { val q = FloatArray(3); val xy = FloatArray(2 * n)
            for (i in 0 until n) { p.toCam(pts[i][0], pts[i][1], pts[i][2], q); xy[2 * i] = q[0] / q[2] + rnd.nextGaussian().toFloat() * 0.0007f; xy[2 * i + 1] = q[1] / q[2] + rnd.nextGaussian().toFloat() * 0.0007f }
            return ScanTrack.Feat(xy, des) }
        for (jump in listOf(ScanTrack.Fix.NONE, ScanTrack.Fix(0.05, doubleArrayOf(0.05, 0.12, -0.03)))) {
            val tr = ScanTrack(c, 0.3f); var moves = 0
            for (i in 0 until 40) { val t = truth(i); val raw = if (i < 20) t else jump.apply(t); if (tr.step(i, feat(t), raw, 700f).moved) moves++
                if (i >= 22) { val p = tr.fix.apply(raw); val e = Math.sqrt((0..2).sumOf { ((p.t[it] - t.t[it]) * (p.t[it] - t.t[it])).toDouble() }); assertTrue("$i $e", e < 0.01) } }
            assertEquals(if (jump === ScanTrack.Fix.NONE) 0 else 1, moves); assertTrue(tr.unsettled().isEmpty())
            val p = tr.fixes[20]!!.apply(jump.apply(truth(20))); assertEquals(truth(20).t[1], p.t[1], 0.01f)
        }
    }

    /** 前の縦の稜 2 本だけ丸い箱の輪郭（48 枚） */
    private fun roundedBoxViews(hx: Double, hy: Double, hz: Double, r: Double): List<ScanRound.Seen> {
        val pts = ArrayList<FloatArray>()
        for (y in doubleArrayOf(-hy, hy)) { for (sx in intArrayOf(-1, 1)) { pts += floatArrayOf((sx * hx).toFloat(), y.toFloat(), (-hz).toFloat())
            for (i in 0..12) { val a = PI / 2 * i / 12; pts += floatArrayOf((sx * (hx - r + r * cos(a))).toFloat(), y.toFloat(), (hz - r + r * sin(a)).toFloat()) } } }
        return hullViews(pts)
    }

    private fun cylinderViews(r: Double, hy: Double) = hullViews((0 until 96).map { val a = 2 * PI * it / 48; floatArrayOf((r * cos(a)).toFloat(), (if (it < 48) hy else -hy).toFloat(), (r * sin(a)).toFloat()) })

    private fun hullViews(pts: List<FloatArray>): List<ScanRound.Seen> {
        val w = 960; val h = 540; val f = 700f; val q = FloatArray(3)
        return (0 until 48).map { i -> val a = 2 * PI * i / 48 + 0.03; val el = if (i % 3 == 0) 0.25f else if (i % 3 == 1) 0.45f else 0.02f
            val pose = Pose.lookAt(floatArrayOf((0.45 * sin(a)).toFloat(), el, (0.45 * cos(a)).toFloat()), floatArrayOf(0f, 0f, 0f))
            val uv = pts.map { pose.toCam(it[0], it[1], it[2], q); doubleArrayOf((q[0] / q[2] * f + w / 2).toDouble(), (q[1] / q[2] * f + h / 2).toDouble()) }.sortedWith(compareBy({ it[0] }, { it[1] }))
            // 凸包（単調な鎖）を塗る
            fun half(l: List<DoubleArray>): List<DoubleArray> { val o = ArrayList<DoubleArray>(); for (c in l) { while (o.size > 1) { val x = o[o.size - 2]; val y = o.last(); if ((y[0] - x[0]) * (c[1] - x[1]) - (y[1] - x[1]) * (c[0] - x[0]) <= 0) o.removeAt(o.size - 1) else break }; o += c }; return o.dropLast(1) }
            val hull = half(uv) + half(uv.reversed()); val m = ScanEdgeHull.fillPoly(FloatArray(hull.size * 2) { hull[it / 2][it % 2].toFloat() }, w, h)
            ScanRound.Seen(ScanLathe.view(IntArray(w * h) { if (m[it].toInt() != 0) 0x202020 else 0xB0A080 }, w, h, w), ScanLathe.Cam(DoubleArray(12) { if (it < 9) pose.r[it].toDouble() else pose.t[it - 9].toDouble() }, f.toDouble(), f.toDouble(), w / 2.0, h / 2.0)) }
    }

    /** v0.113.0：前の縦の稜 2 本だけ半径 10 mm の箱（120×140×190 mm）。粗い箱を 1〜2 mm ずらして渡し、写真の輪郭から面と丸みが戻るか */
    @Test fun roundFoundFromOutlines() {
        val hx = 0.07; val hy = 0.095; val hz = 0.06; val r = 0.010; val seen = roundedBoxViews(hx, hy, hz, r)
        val ax = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0))
        val pos = arrayOf(doubleArrayOf(-hx - 0.0015, hx + 0.001), doubleArrayOf(-hy, hy + 0.002), doubleArrayOf(-hz + 0.0015, hz)); val log = StringBuilder()
        val rad = ScanRound.fit(ax, pos, seen, log)!!; println(log)
        for ((k, v) in listOf(hx, hy, hz).withIndex()) for (s in 0..1) assertEquals("$k $s $log", if (s == 0) -v else v, pos[k][s], 0.0011)
        // 縦（y）の稜：e の下の桁が z、上の桁が x。前（z+）の 2 本だけ丸い
        for (k in 0..2) for (e in 0..3) assertEquals("$k $e $log", if (k == 1 && e and 1 == 1) r else 0.0, rad[k][e], 0.0021)
    }

    /** v0.114.0：表面のまばらな点（3 割は外れた点）と輪郭だけから、箱の寸法と丸みが出るか。円柱は「箱」にしないか */
    @Test fun outerBoxFromSparsePoints() {
        val rnd = Random(3); val hx = 0.07; val hy = 0.095; val hz = 0.06; val seen = roundedBoxViews(hx, hy, hz, 0.010); val half = doubleArrayOf(hx, hy, hz); val log = StringBuilder()
        val pts = FloatArray(600 * 3); val c = FloatArray(3)
        for (i in 0 until 600) { val p = DoubleArray(3) { (rnd.nextDouble() * 2 - 1) * half[it] }
            if (i % 10 < 7) { val k = if (i % 5 == 0) 1 else if (i % 2 == 0) 0 else 2; p[k] = half[k] * (if (k == 1 || rnd.nextBoolean()) 1 else -1) + rnd.nextGaussian() * 0.001 }
            for (k in 0..2) pts[i * 3 + k] = p[k].toFloat() }
        val b = ScanOuter.find(pts, c, 0.25f, -0.095f, seen, log); println(log)
        assertNotNull("$log", b)
        val d = (0..2).map { b!!.size(it) }.sorted(); for ((x, y) in d.zip(listOf(0.12, 0.14, 0.19))) assertEquals("$log", y, x, 0.0021)
        assertEquals("$log", 2, b!!.rad.sumOf { e -> e.count { it > 0.007 } })
        val cyl = FloatArray(600 * 3); for (i in 0 until 600) { val a = rnd.nextDouble() * 2 * PI; cyl[i * 3] = (0.06 * cos(a)).toFloat(); cyl[i * 3 + 1] = ((rnd.nextDouble() * 2 - 1) * hy).toFloat(); cyl[i * 3 + 2] = (0.06 * sin(a)).toFloat() }
        val o = ScanOuter.find(cyl, c, 0.25f, -0.095f, cylinderViews(0.06, hy), log); println(log)
        assertNull("$log", o)
    }

    /** v0.115.0：位置が 8 mm、向きが 0.5° 流れた写真 1 枚を、箱の輪郭だけで元に戻せるか。合っている写真は動かさないか */
    @Test fun alignBringsDriftedPhotoBack() {
        val hx = 0.07; val hy = 0.095; val hz = 0.06; val r = 0.010; val seen = roundedBoxViews(hx, hy, hz, r)
        val ax = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0)); val rad = Array(3) { k -> DoubleArray(4) { e -> if (k == 1 && e and 1 == 1) r else 0.0 } }
        val b = ScanOuter.Box(ax, arrayOf(doubleArrayOf(-hx, hx), doubleArrayOf(-hy, hy), doubleArrayOf(-hz, hz)), rad, 1.0)
        for (i in intArrayOf(1, 6, 13, 27)) { val c = seen[i].c; val R = ScanBA.rodrigues(0.004, -0.006, 0.005); val q = DoubleArray(12) { if (it < 9) (0..2).sumOf { m -> R[it / 3 * 3 + m] * c.p[m * 3 + it % 3] } else c.p[it] }
            q[9] += 0.0066 * c.p[0] + 0.0045 * c.p[1]; q[10] += 0.0066 * c.p[3] + 0.0045 * c.p[4]; q[11] += 0.0066 * c.p[6] + 0.0045 * c.p[7]
            val m = ScanOuter.align(b, ScanRound.Seen(seen[i].v, c.with(q)))!!; val z = ScanOuter.align(b, seen[i])!!
            // 箱の角の写る位置で比べる（画素。1 画素 ≒ 0.7 mm）
            val o = DoubleArray(3); val t = DoubleArray(3); for (x in doubleArrayOf(-hx, hx)) for (y in doubleArrayOf(-hy, hy)) { c.proj(x, y, -hz, t); c.with(m.p).proj(x, y, -hz, o); assertEquals("$i ${m.move} ${m.before} ${m.after}", 0.0, sqrt((o[0] - t[0]) * (o[0] - t[0]) + (o[1] - t[1]) * (o[1] - t[1])), 2.0) }
            assertTrue("$i ${m.before} ${m.after}", m.after > m.before + 0.1); assertTrue("$i 動きすぎ ${z.move}", z.move < 0.002 || z.after < z.before + 0.1) }
    }

    /** v0.115.0：奥の光る丸（明暗が逆になる）と雑音があっても、網の線と穴を分けられるか。繰り返しのない模様は網としないか */
    @Test fun latticeFoundThroughBrightSpot() {
        val rnd = Random(7); val w = 400; val h = 380; val on = BooleanArray(w * h) { val x = it % w - 200.0; val y = it / w - 190.0; x * x + y * y < 180.0 * 180.0 }; val wire = BooleanArray(w * h); val g = FloatArray(w * h)
        for (i in g.indices) { val x = i % w + 2.5 * sin(i / w / 90.0); val y = i / w + 2.0 * cos(i % w / 110.0); fun d(p: Double): Double { val f = p - Math.floor(p); return minOf(f, 1 - f) }
            val a = (x + y) / 14.0; val b = (x - y) / 14.0; wire[i] = minOf(d(a), d(b)) < 0.14; val dx = i % w - 220.0; val dy = i / w - 170.0; val spot = dx * dx + dy * dy < 45.0 * 45.0
            g[i] = ((if (wire[i]) 0.0 else if (spot) 1.5 else -1.0) + 0.5 + rnd.nextGaussian() * 0.5).toFloat() }
        val f = ScanLattice.fit(g, on, w, h)!!; assertTrue("${f.fit}", f.fit > ScanLattice.MIN_FIT); for (p in f.period) assertEquals(14.0 / sqrt(2.0), p, 0.3)
        var ok = 0; var n = 0; for (i in g.indices) if (on[i]) { n++; if (((if (f.up) f.v[i] else 1 - f.v[i]) > f.cut) == wire[i]) ok++ }; assertTrue("${ok / n.toDouble()}", ok > 0.88 * n)
        val z = ScanLattice.fit(FloatArray(w * h) { rnd.nextGaussian().toFloat() }, on, w, h); assertTrue("${z?.fit}", z == null || z.fit < ScanLattice.MIN_FIT)
    }

    /** v0.116.0：途中の写真だけ ARCore の位置が 200 mm 跳んで戻ったとき、位置に頼らない照合だけで元に戻せるか。跳びがなければ動かさないか */
    @Test fun netRepairsTrackingJump() {
        val rnd = Random(11); val n = 40; val m = 500; val X = Array(m) { FloatArray(3) { k -> ((rnd.nextDouble() - 0.5) * (if (k == 1) 0.4 else 0.9)).toFloat() } }; val f = 930f; val k = doubleArrayOf(930.0, 930.0, 640.0, 360.0)
        val pose = List(n) { i -> val a = i * 0.16; val el = if (i % 14 < 7) 0.15f else 0.32f; Pose.lookAt(floatArrayOf((0.55 * sin(a)).toFloat(), el, (0.55 * cos(a)).toFloat()), floatArrayOf(0f, 0f, 0f)) }; val q = FloatArray(3)
        val kp = pose.map { p -> FloatArray(m * 2) { 0f }.also { u -> for (j in 0 until m) { p.toCam(X[j][0], X[j][1], X[j][2], q); u[j * 2] = if (q[2] > 0.1f) f * q[0] / q[2] + 640 + (rnd.nextGaussian() * 0.5).toFloat() else -1f; u[j * 2 + 1] = if (q[2] > 0.1f) f * q[1] / q[2] + 360 + (rnd.nextGaussian() * 0.5).toFloat() else -1f } } }
        val pairs = ArrayList<ScanBA.Pair>(); for (a in 0 until n) for (b in a + 1..min(n - 1, a + 6)) { val id = (0 until m).filter { j -> rnd.nextInt(3) == 0 && listOf(a, b).all { kp[it][j * 2] in 0f..1280f && kp[it][j * 2 + 1] in 0f..720f } }.take(90); if (id.size > 30) pairs += ScanBA.Pair(a, b, IntArray(id.size * 2) { val j = id[it / 2]; if (it % 2 == 1 && rnd.nextInt(10) == 0) rnd.nextInt(m) else j }, true) }
        val rot = pose.map { it.r }; val good = pose.map { p -> FloatArray(3) { p.t[it] + (rnd.nextGaussian() * 0.002).toFloat() } }; val log = StringBuilder()
        assertNull("$log", ScanNet.fix(kp, pairs, rot, good, k, log))
        val bad = good.mapIndexed { i, t -> if (i in 18 until 29) floatArrayOf(t[0] + 0.16f, t[1], t[2] - 0.12f) else t }; val r = ScanNet.fix(kp, pairs, rot, bad, k, log); println(log); assertNotNull("$log", r)
        for (i in 0 until n) { val e = sqrt((0..2).sumOf { (r!!.pos[i][it] - pose[i].t[it]).toDouble().let { d -> d * d } }); assertTrue("$i $e $log", e < 0.02) }
    }

    /** v0.119.0：模様のある地面の上の柱と、その横の棒。深度がなく全部が中身とされた升のうち、間のすき間だけが空き、柱と棒は残るか。無地の床では何も起きないか */
    @Test fun groundSeenThroughGapClearsIt() {
        val w = 480; val h = 270; val f = 350f; val rnd = Random(3); val tx = IntArray(200 * 200) { 60 + rnd.nextInt(140) }; val q = FloatArray(3)
        // 柱：x −0.10〜0.10、棒：中心 x 0.17 半径 0.015 の縦の円柱。高さ 0〜0.3、奥行き ±0.1
        fun scene(plain: Boolean) = (0 until 24).map { i -> val a = 2 * PI * i / 24; val el = doubleArrayOf(0.45, 0.8, 1.15)[i % 3]; val p = Pose.lookAt(floatArrayOf((1.0 * sin(a)).toFloat(), (0.15 + 0.9 * el).toFloat(), (1.0 * cos(a)).toFloat()), floatArrayOf(0.05f, 0.1f, 0f)); val g = FloatArray(w * h)
            for (y in 0 until h) for (x in 0 until w) { val u = (x + 0.5f - w / 2f) / f; val v = (y + 0.5f - h / 2f) / f; val d = FloatArray(3) { p.r[it * 3] * u + p.r[it * 3 + 1] * v + p.r[it * 3 + 2] }; var k = -p.t[1] / d[1]; var c = 128f
                if (k < 0) k = 9f else if (!plain) { val gx = ((p.t[0] + k * d[0] + 2) / 0.02f).toInt(); val gz = ((p.t[2] + k * d[2] + 2) / 0.02f).toInt(); if (gx in 0..199 && gz in 0..199) c = tx[gz * 200 + gx].toFloat() }
                var t0 = 0f; var t1 = 9f; for ((e, b) in listOf(0 to (-0.10f to 0.10f), 1 to (0f to 0.3f), 2 to (-0.1f to 0.1f))) { val m = (b.first - p.t[e]) / d[e]; val n = (b.second - p.t[e]) / d[e]; t0 = maxOf(t0, min(m, n)); t1 = min(t1, maxOf(m, n)) }; if (t0 < t1 && t0 < k) { k = t0; c = 200f }
                val ox = p.t[0] - 0.17f; val oz = p.t[2]; val aa = d[0] * d[0] + d[2] * d[2]; val bb = ox * d[0] + oz * d[2]; val di = bb * bb - aa * (ox * ox + oz * oz - 0.015f * 0.015f); if (di > 0) { val t = (-bb - sqrt(di)) / aa; if (t < k && p.t[1] + t * d[1] in 0f..0.3f) c = 40f }
                g[y * w + x] = c }
            ScanImg(w, h, g, IntArray(w * h), Intrinsics(f, f, w / 2f, h / 2f, w, h, 0.5f), p) }
        val vx = 0.01f; val lo = intArrayOf(-12, 1, -10); val n = intArrayOf(36, 30, 21); val cy = ScanCylinder.Cyl(doubleArrayOf(0.17, 0.15, 0.0), doubleArrayOf(0.0, 1.0, 0.0), 0.015, -0.15, 0.15, 20, 180.0, 2.0, 0, 1.0, 0.0, 1.0, false)
        for (plain in listOf(false, true)) { val im = scene(plain); val occ = ByteArray(n[0] * n[1] * n[2]) { 1 }; val log = StringBuilder(); val gs = ScanGround.Seen.of(im.size, { im[it] }, doubleArrayOf(0.0, 0.0, 0.0), FloatArray(3), 2)
            // v0.120.0：同じ証拠での部品の検査：本物の中は地面が見えず、何もない所は見える。棒を知らなければ「説明できない塊」が残り、知っていれば残らない
            if (!plain) { val pts = { x: Double -> (5..25 step 5).map { doubleArrayOf(x, it / 100.0, 0.0) } }; val post = { p: DoubleArray -> abs(p[0]) < 0.122 && abs(p[2]) < 0.122 && p[1] < 0.322 }; val rod = { p: DoubleArray -> hypot(p[0] - 0.17, p[2]) < 0.037 && p[1] < 0.322 }
                val a0 = gs.against(pts(0.0)); val a1 = gs.against(pts(0.17)); val a2 = gs.against(pts(-0.17)); val c = floatArrayOf(0.03f, 0.15f, 0f); val l0 = gs.leftover(c, 0.45f, 0f) { post(it) }; val l1 = gs.leftover(c, 0.45f, 0f) { post(it) || rod(it) }
                println("検査 柱 $a0 棒 $a1 空 $a2 残り 棒を知らない $l0 知っている $l1"); assertTrue("$a0 $a1 $a2", a0 < 0.02 && a1 < 0.1 && a2 > 0.3); assertTrue("$l0 $l1", l0 > 30 && l1 < 1.0) }
            gs.clear(occ, lo, n, vx, listOf(cy), null, log)
            fun at(x: Double, y: Double) = (-3..3).count { z -> val i = Math.round(x / vx).toInt() - lo[0]; val j = Math.round(y / vx).toInt() - lo[1]; occ[((z - lo[2]) * n[1] + j) * n[0] + i].toInt() != 0 } / 7.0
            println("$log 柱 ${at(0.0, 0.2)} 棒 ${at(0.17, 0.2)} すき間 ${at(0.13, 0.2)} ${at(0.14, 0.25)}"); val ps = (-1..1).minOf { at(it * 0.08, 0.2) }
            assertEquals("$plain $log", 1.0, ps, 0.0); assertTrue("$log", occ[((0 - lo[2]) * n[1] + 20 - lo[1]) * n[0] + 17 - lo[0]].toInt() != 0); for (x in -8..8) for (y in 3..28) for (z in -8..8) assertTrue("柱 $plain $x $y $z", occ[((z - lo[2]) * n[1] + y - lo[1]) * n[0] + x - lo[0]].toInt() != 0)
            if (plain) assertTrue("$log", at(0.13, 0.2) == 1.0) else assertTrue("$log", at(0.13, 0.2) < 0.3 && at(0.14, 0.25) < 0.3) }
    }

    @Test fun widestGapWrapsAround() { assertEquals(115.0, ScanSil.widestGap(listOf(165.0, 56.0, 29.0, -45.0, -51.0, -80.0, 57.0)), 0.01); assertEquals(360.0, ScanSil.widestGap(listOf(10.0)), 0.01); assertEquals(30.0, ScanSil.widestGap((0 until 12).map { it * 30.0 - 180 }), 0.01) }

    /** v0.117.0：近い物と遠い背景、レンズの歪み、少しずつたまるずれと跳びがあるとき、網平均でカメラどうしの距離が正しくなり、歪みも分かるか */
    @Test fun networkAdjustmentWeighsAnglesAndMoves() {
        val rnd = Random(5); val n = 36; val m = 700; val X = Array(m) { j -> val far = j % 3 == 0; val a = rnd.nextDouble() * 2 * PI; if (far) floatArrayOf((2.5 * sin(a)).toFloat(), (rnd.nextDouble() * 1.2 - 0.6).toFloat(), (2.5 * cos(a)).toFloat()) else FloatArray(3) { ((rnd.nextDouble() - 0.5) * 0.6).toFloat() } }
        val k = doubleArrayOf(930.0, 930.0, 640.0, 360.0); val q = FloatArray(3)
        val pose = List(n) { i -> val a = i * 0.17; val el = if (i % 12 < 6) 0.12f else 0.36f; Pose.lookAt(floatArrayOf((0.6 * sin(a)).toFloat(), el, (0.6 * cos(a)).toFloat()), floatArrayOf(0f, 0f, 0f)) }
        val kp = pose.map { p -> FloatArray(m * 2) { -1f }.also { u -> for (j in 0 until m) { p.toCam(X[j][0], X[j][1], X[j][2], q); if (q[2] < 0.1f) continue; val x = q[0] / q[2]; val y = q[1] / q[2]; val r2 = x * x + y * y; val d = 1 + 0.08 * r2 - 0.13 * r2 * r2; u[j * 2] = (930 * x * d + 640 + rnd.nextGaussian() * 0.4).toFloat(); u[j * 2 + 1] = (930 * y * d + 360 + rnd.nextGaussian() * 0.4).toFloat() } } }
        val pairs = ArrayList<ScanBA.Pair>(); for (a in 0 until n) for (b in a + 1..min(n - 1, a + 6)) { val id = (0 until m).filter { j -> rnd.nextInt(2) == 0 && listOf(a, b).all { kp[it][j * 2] in 0f..1280f && kp[it][j * 2 + 1] in 0f..720f } }.take(80); if (id.size > 12) pairs += ScanBA.Pair(a, b, id.flatMap { listOf(it, it) }.toIntArray()) }
        val rot = pose.map { it.r }; val d = FloatArray(3); val pos = pose.mapIndexed { i, p -> for (c in 0..2) d[c] += (rnd.nextGaussian() * 0.004).toFloat(); FloatArray(3) { p.t[it] + d[it] + (if (i in 14 until 23) floatArrayOf(0.12f, 0f, -0.1f)[it] else 0f) } }; val log = StringBuilder()
        fun l(a: FloatArray, b: FloatArray) = sqrt((0..2).sumOf { (a[it] - b[it]).toDouble().let { v -> v * v } })
        fun err(t: List<FloatArray>): Double { return (0 until n).toList().flatMap { i -> (i + 1 until n).toList().map { j -> abs(l(t[i], t[j]) - l(pose[i].t, pose[j].t)) } }.sorted().let { it[it.size * 9 / 10] } }
        val f = ScanNet.fix(kp, pairs, rot, pos, k, log); val g = ScanNet.adjust(kp, pairs, rot, pos, f?.rot ?: rot, f?.pos ?: pos, k, log); assertNotNull("$log", g)
        val e0 = err(pos); val e1 = err(f?.pos ?: pos); val e2 = err(g!!.pos); println("$log カメラどうしの距離のずれ %.1f → %.1f → %.1f mm".format(e0 * 1000, e1 * 1000, e2 * 1000)); assertTrue("$e0 $e1 $e2 $log", e2 < 0.012 && e2 < 0.6 * e1)
    }

    /** v0.116.0：円柱（半径 17 mm）を軸線から見つけ、同じ太さの角柱は円柱としないか */
    @Test fun cylinderFoundPrismRejected() {
        val r = 0.017; val L = 0.13; val w = 960; val h = 540; val f = 700f; val q = FloatArray(3); val ln = doubleArrayOf(0.35, 0.8, 0.48)
        fun views(n: Int) = (0 until 40).map { i -> val a = 2 * PI * i / 40; val el = doubleArrayOf(0.02, 0.18, 0.34)[i % 3]; val p = Pose.lookAt(floatArrayOf((0.42 * sin(a)).toFloat(), el.toFloat(), (0.42 * cos(a)).toFloat()), floatArrayOf(0f, 0f, 0f)); val px = IntArray(w * h) { 0xA8A090 }; val z = FloatArray(w * h) { 9f }
            for (j in 0 until n) { val t0 = 2 * PI * j / n; val t1 = 2 * PI * (j + 1) / n; val tm = (t0 + t1) / 2; val sh = (40 + 170 * maxOf(0.0, sin(tm) * ln[0] + cos(tm) * ln[2])).toInt().coerceIn(0, 255); val c = (sh shl 16) or (sh shl 8) or sh
                val v = listOf(t0 to -L, t1 to -L, t1 to L, t0 to L).map { (t, y) -> p.toCam((r * sin(t)).toFloat(), y.toFloat(), (r * cos(t)).toFloat(), q); floatArrayOf(q[0] / q[2] * f + w / 2, q[1] / q[2] * f + h / 2, q[2]) }
                val mk = ScanEdgeHull.fillPoly(FloatArray(8) { v[it / 2][it % 2] }, w, h); val d = v.sumOf { it[2].toDouble() }.toFloat() / 4; for (k in mk.indices) if (mk[k].toInt() != 0 && d < z[k]) { z[k] = d; px[k] = c } }
            ScanRound.Seen(ScanLathe.view(px, w, h, w), ScanLathe.Cam(DoubleArray(12) { if (it < 9) p.r[it].toDouble() else p.t[it - 9].toDouble() }, f.toDouble(), f.toDouble(), w / 2.0, h / 2.0)) }
        val log = StringBuilder(); val c = ScanCylinder.find(views(64), DoubleArray(3), 0.4, -0.5, 2, log).filter { it.ok }; println(log); assertEquals("$log", 1, c.size); assertEquals("$log", r, c[0].r, 0.0012); assertTrue("$log", abs(c[0].d[1]) > 0.9995)
        for (n in intArrayOf(4, 6)) { val l2 = StringBuilder(); val e = ScanCylinder.find(views(n), DoubleArray(3), 0.4, -0.5, 2, l2).filter { it.ok }; println("$n 角柱\n$l2"); assertEquals("$n $l2", 0, e.size) }
    }

    /** v0.135.0：葉の出た丸い器（高さ 50 mm、口の半径 56 mm）を見つけ、四角い鉢・球は器としないか */
    @Test fun vesselUnderLeavesFound() {
        val w = 960; val h = 540; val f = 700f; val q = FloatArray(3); val poses = (0 until 42).map { i -> val a = 2 * PI * i / 42; val y = doubleArrayOf(0.16, 0.3, 0.42)[i % 3]; Pose.lookAt(floatArrayOf((0.4 * sin(a)).toFloat(), y.toFloat(), (0.4 * cos(a)).toFloat()), floatArrayOf(0f, 0.08f, 0f)) }
        val rnd = Random(4); val leaves = (0 until 60).map { val a = rnd.nextDouble() * 2 * PI; val r = rnd.nextDouble() * 0.09; val y = 0.075 + rnd.nextDouble() * 0.15; val x0 = r * sin(a); val z0 = r * cos(a); val b = rnd.nextDouble() * 2 * PI; val l = 0.03; val u = doubleArrayOf(l * sin(b), 0.3 * l, l * cos(b)); val v = doubleArrayOf(0.25 * l * cos(b), 0.1 * l, -0.25 * l * sin(b))
            (0 until 4).map { c -> val g = if (c == 1 || c == 2) 1 else 0; val e = if (c >= 2) 1 else 0; DoubleArray(3) { d -> doubleArrayOf(x0, y, z0)[d] + g * u[d] + e * v[d] } } }
        fun run(side: Int, prof: List<Pair<Double, Double>>, top: Boolean, leaf: Boolean): Pair<ScanLathe.Result?, String> {
            val faces = ArrayList<Pair<List<DoubleArray>, Int>>(); fun p(j: Int, k: Int) = (2 * PI * (k + 0.5) / side).let { a -> val r = prof[j].second / (if (side < 9) cos(PI / side) else 1.0); doubleArrayOf(r * sin(a), prof[j].first, r * cos(a)) }
            for (j in 0 until prof.size - 1) for (k in 0 until side) faces += listOf(p(j, k), p(j, k + 1), p(j + 1, k + 1), p(j + 1, k)) to 0x484C50
            if (top) for (k in 0 until side) faces += listOf(p(prof.size - 1, k), p(prof.size - 1, k + 1), doubleArrayOf(0.0, 0.03, 0.0), doubleArrayOf(0.0, 0.03, 0.0)) to 0x707880
            if (leaf) for (l in leaves) faces += l to 0x306020
            val views = poses.map { o -> val px = IntArray(w * h) { 0xA8A090 }; val z = FloatArray(w * h) { 9f }
                for ((c, rgb) in faces) { val v = c.map { o.toCam(it[0].toFloat(), it[1].toFloat(), it[2].toFloat(), q); floatArrayOf(q[0] / q[2] * f + w / 2, q[1] / q[2] * f + h / 2, q[2]) }; val mk = ScanEdgeHull.fillPoly(FloatArray(8) { v[it / 2][it % 2] }, w, h); val d = v.sumOf { it[2].toDouble() }.toFloat() / 4; for (i in mk.indices) if (mk[i].toInt() != 0 && d < z[i]) { z[i] = d; px[i] = rgb } }
                ScanLathe.view(px, w, h, w) }
            val log = StringBuilder(); return ScanLathe.vessel(views, poses, doubleArrayOf(f.toDouble(), f.toDouble(), w / 2.0, h / 2.0), floatArrayOf(0.01f, 0.13f, -0.008f), 0.28f, 0f, 2, log) to log.toString() }
        val pot = (0..10).map { it * 0.005 to 0.044 + 0.012 * it / 10 }
        val (v, l) = run(64, pot, true, true); println(l); assertNotNull(l, v); val s = v!!.solids[0]; assertEquals(l, 0.0, hypot(s.o[0], s.o[2]), 0.0015); assertEquals(l, 0.05, s.h.last(), 0.003); assertEquals(l, 0.050, s.radius(0.025), 0.0015); assertNotNull(v.inside)
        run(4, pot, true, true).let { (a, m) -> println("四角い鉢 $m"); assertNull(m, a) }
        run(64, (1..19).map { 0.04 * (1 - cos(PI * it / 20)) to 0.04 * sin(PI * it / 20) }, false, false).let { (a, m) -> println("球 $m"); assertNull(m, a) }
    }

    /** v0.116.0：上の段と下の段が 24° 空いていれば知らせ、間の高さを撮れば消えるか */
    @Test fun gapBetweenTiersIsReported() {
        fun at(az: Double, el: Double) = floatArrayOf((0.5 * cos(Math.toRadians(el)) * sin(Math.toRadians(az))).toFloat(), (0.5 * sin(Math.toRadians(el))).toFloat(), (0.5 * cos(Math.toRadians(el)) * cos(Math.toRadians(az))).toFloat())
        val c = ScanGuide.Coverage(FloatArray(3)); for (a in 0 until 360 step 12) { c.mark(at(a.toDouble(), -4.0)); c.mark(at(a.toDouble(), 20.0)) }
        val g = c.gap(at(33.0, -4.0)); assertNotNull(g); assertEquals(24f, g!![1], 1f); assertEquals(12f, g[0], 1f); assertTrue(c.bridges(at(33.0, 8.0))); assertFalse(c.bridges(at(33.0, 20.0)))
        for (a in intArrayOf(28, 38)) c.mark(at(a.toDouble(), 8.0)); assertNull(c.gap(at(33.0, -4.0)))
    }

    /** v0.131.0：上からの写真が無い 90° ごとに 1 枚を求め、その中のどの升で撮っても消えるか */
    @Test fun topPhotosAreAskedPerQuadrant() {
        val az = ScanParams.COVER_AZ; val n = IntArray(az * ScanParams.COVER_EL) { ScanGuide.NEED[it / az] }
        assertEquals(0, ScanGuide.topMissing(ScanGuide.shortage(n))); assertEquals(4, ScanGuide.shortage(n).sum())
        n[4 * az] = 1; n[4 * az + 5] = 1; assertEquals(2, ScanGuide.shortage(n).sum())
        n[4 * az + 7] = 1; n[4 * az + 11] = 1; assertEquals(0, ScanGuide.shortage(n).sum())
        n[az] = 3; assertEquals(1, ScanGuide.shortage(n)[az])
        for (a in 0 until az) n[3 * az + a] = 0; assertEquals(4, ScanGuide.topMissing(ScanGuide.shortage(n)))
        n[3 * az + 1] = 1; n[3 * az + 8] = 2; assertEquals(2, ScanGuide.topMissing(ScanGuide.shortage(n)))
    }

    /** 物の範囲は、離れた少数の点に引っぱられず、点が少なければ出さない */
    @Test fun extentIgnoresStrayPoints() {
        val r = java.util.Random(1); val p = FloatArray(3000) { r.nextFloat() * 0.1f }; for (i in 0 until 10) p[i * 3] = 5f
        val (lo, hi) = ScanGuide.extent(p)!!; for (k in 0..2) { assertEquals(0f, lo[k], 0.005f); assertEquals(0.1f, hi[k], 0.005f) }
        assertNull(ScanGuide.extent(p.copyOf(300)))
    }

    /** 壁で水平に撮れない向きを外すと、次は同じ方位の斜め上を求め、それも外すと求めなくなるか。上からの段も 90° ごとに外せるか */
    @Test fun skippedCellsAreNotAsked() {
        val az = ScanParams.COVER_AZ; val n = IntArray(az * ScanParams.COVER_EL) { ScanGuide.NEED[it / az] }; n[4 * az] = 1; n[4 * az + 4] = 1; n[4 * az + 7] = 1
        n[az + 11] = 0; n[2 * az + 11] = 0
        val skip = BooleanArray(n.size); val asked = ArrayList<Int>()
        while (true) { val t = ScanGuide.target(ScanGuide.shortage(n, skip), az); if (t < 0) break; asked += t; skip[t] = true }
        assertEquals(listOf(az + 11, 2 * az + 11, 4 * az + 10), asked)
        assertEquals(-1, ScanGuide.azStep(az, az + 11)); assertEquals(-1, ScanGuide.target(ScanGuide.shortage(n), -1))
        // 斜め上にいても、足りない水平の段を先に
        assertEquals(az + 11, ScanGuide.target(ScanGuide.shortage(n), 2 * az + 5))
    }

    /** v0.114.0：深度の荒れた同じ面（黒い板）を続けて見ても、面が重複して残らないか */
    @Test fun sameFaceKeptOnce() {
        val rnd = Random(5); val sf = ScanSurf(); val c = listOf(doubleArrayOf(-0.07, -0.09, 0.0), doubleArrayOf(0.07, -0.09, 0.0), doubleArrayOf(0.07, 0.09, 0.0), doubleArrayOf(-0.07, 0.09, 0.0))
        for (r in 0 until 6) { val n = 1200; val p = FloatArray(n * 3); val q = FloatArray(n * 3)
            for (i in 0 until n) { p[i * 3] = ((rnd.nextDouble() - 0.5) * 0.13).toFloat(); p[i * 3 + 1] = ((rnd.nextDouble() - 0.5) * 0.17).toFloat(); p[i * 3 + 2] = (rnd.nextGaussian() * 0.005).toFloat()
                val v = ScanSurf.unit(doubleArrayOf(rnd.nextGaussian() * 0.5, rnd.nextGaussian() * 0.5, 1.0)); for (k in 0..2) q[i * 3 + k] = v[k].toFloat() }
            val f = ScanFace.Face(doubleArrayOf(0.001 * (r % 2), 0.0, 0.001 * (r % 3)), doubleArrayOf(0.0, 0.0, 1.0), c.map { doubleArrayOf(it[0], it[1], 0.001 * (r % 3)) }, 0.0252, listOf(0, 1, 2, 3))
            sf.update(Mesh(p, q, IntArray(n), FloatArray(n) { 9f }, IntArray(0)), -1f, 0.003f, listOf(f))
            assertEquals("$r", 1, sf.surfs.count { it.face }) }
    }

    /** v0.113.0：投影の微分の式が、数値微分と合うか */
    @Test fun projectionDerivative() {
        val R = ScanBA.rodrigues(0.3, -0.5, 0.2); val t = doubleArrayOf(0.05, -0.02, 0.6); val k = doubleArrayOf(930.0, 932.0, 640.0, 361.0, 0.06, -0.12); val J = DoubleArray(12); val o = DoubleArray(2); val a = DoubleArray(2); val b = DoubleArray(2); val tmp = DoubleArray(12)
        ScanBA.projectJ(R, t, 0.1, 0.07, -0.05, k, o, J)
        for (p in 0 until 6) { fun at(e: Double, out: DoubleArray) { val d = DoubleArray(6); d[p] = e; val dR = ScanBA.rodrigues(d[0], d[1], d[2]); val tn = DoubleArray(3) { r -> dR[r * 3] * t[0] + dR[r * 3 + 1] * t[1] + dR[r * 3 + 2] * t[2] + d[3 + r] }; ScanBA.projectJ(ScanBA.mul3(dR, R), tn, 0.1, 0.07, -0.05, k, out, tmp) }
            at(1e-5, a); at(-1e-5, b); for (r in 0..1) assertEquals("$p $r", (a[r] - b[r]) / 2e-5, J[r * 6 + p], 0.01) }
    }

    /** v0.113.0：歪み取りの 1 回の読み出し（縦横の重みの積）が、2×2 点×双線形の平均と同じ値か */
    @Test fun undistortSeparable() {
        val rnd = Random(1); val w = 160; val h = 90; val px = IntArray(w * h) { rnd.nextInt(0x1000000) }; val f = 116.0; val cx = 81.3; val cy = 43.8; val k1 = 0.06; val k2 = -0.12
        for (ow in intArrayOf(160, 80, 46)) { val oh = Math.round(ow * 9f / 16f); val s = ow.toDouble() / w
            val im = ScanImg.undistortImg(px, w, h, f, f, cx, cy, k1, k2, ow, oh, Pose(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), FloatArray(3)))
            for (y in 4 until oh - 4) for (x in 4 until ow - 4) { val xn = (x - ((cx + 0.5) * s - 0.5)) / (f * s); val yn = (y - ((cy + 0.5) * s - 0.5)) / (f * s); val r2 = xn * xn + yn * yn; val d = 1 + k1 * r2 + k2 * r2 * r2; var g = 0.0
                for (oy in 0..1) for (ox in 0..1) { val u = f * xn * d + cx + (ox - 0.5) * 0.5 / s; val v = f * yn * d + cy + (oy - 0.5) * 0.5 / s; val i = Math.floor(u).toInt(); val j = Math.floor(v).toInt(); val fu = u - i; val fv = v - j; val o = j * w + i
                    fun c(q: Int): Double { return ((px[q] shr 8) and 255).toDouble() }
                    g += ((c(o) * (1 - fu) + c(o + 1) * fu) * (1 - fv) + (c(o + w) * (1 - fu) + c(o + w + 1) * fu) * fv) / 4 }
                assertEquals("$ow $x $y", g, ((im.rgb[y * ow + x] shr 8) and 255).toDouble() + 0.5, 0.52) } }
    }

    /** v0.121.0：等級は交わり方と残差で決まる。撮影位置を直したら、点も同じ視線で付いてくる */
    @Test fun gradeAndMove() {
        fun look(x: Float, y: Float, z: Float): Pose { val l = sqrt(x * x + y * y + z * z); val f = floatArrayOf(-x / l, -y / l, -z / l); val h = sqrt(f[0] * f[0] + f[2] * f[2]); val r = floatArrayOf(-f[2] / h, 0f, f[0] / h)
            val d = floatArrayOf(f[1] * r[2] - f[2] * r[1], f[2] * r[0] - f[0] * r[2], f[0] * r[1] - f[1] * r[0]); return Pose(floatArrayOf(r[0], d[0], f[0], r[1], d[1], f[1], r[2], d[2], f[2]), floatArrayOf(x, y, z)) }
        fun spread(deg: Double): Double { val a = DoubleArray(9); for (s in listOf(-0.5, 0.5)) { val d = doubleArrayOf(Math.sin(Math.toRadians(deg * s)), 0.0, Math.cos(Math.toRadians(deg * s))); for (r in 0..2) for (c in 0..2) a[r * 3 + c] += ((if (r == c) 1.0 else 0.0) - d[r] * d[c]) / 0.25 }; return ScanGrade.spread(a, 500.0) }
        // 0.5 m・500 px：1 画素は 1 mm。2 本の視線の奥行きの誤差は 1 mm/(√2·sin(角度/2))
        assertEquals(0.001 / (Math.sqrt(2.0) * Math.sin(Math.toRadians(2.0))), spread(4.0), 1e-4); assertTrue(spread(40.0) < 0.0025)
        val from = (0 until 8).map { val t = it * 0.4; look((0.5 * Math.sin(t)).toFloat(), 0.3f, (0.5 * Math.cos(t)).toFloat()) }
        val pts = FloatArray(30) { ((it * 37 % 17) - 8) * 0.01f }; val obs = from.map { FloatArray(40) { j -> if (j % 4 == 0) (j / 4).toFloat() else pts[j / 4 * 3 + j % 4 - 1] } }
        val to = from.map { Pose(it.r, floatArrayOf(it.t[0] + 0.004f, it.t[1] - 0.003f, it.t[2])) }
        val (x, o) = ScanGrade.move(pts, obs, from, to)
        for (t in 0 until 10) { assertEquals(pts[t * 3] + 0.004f, x[t * 3], 2e-5f); assertEquals(pts[t * 3 + 1] - 0.003f, x[t * 3 + 1], 2e-5f); assertEquals(x[t * 3], o[3][t * 4 + 1], 0f) }
        assertEquals(1, ScanGrade.upper(floatArrayOf(0f, 0f, 0f, 1f, 1f, 1f), floatArrayOf(0.002f, 0.02f), 0.3f).size / 3)
        // 床：確かな点が 0 mm、不確かな点が 3 mm にあれば、確かな方に寄る。帯の選び方は数で決まる
        val f = ArrayList<Float>(); val sg = ArrayList<Float>(); for (i in 0 until 300) { val a = i * 0.7; f += (0.25 * Math.cos(a)).toFloat(); f += if (i % 3 == 0) 0f else 0.003f; f += (0.25 * Math.sin(a)).toFloat(); sg += if (i % 3 == 0) 0.0005f else 0.01f }
        assertEquals(0f, ScanFloor.estimate(f.toFloatArray(), floatArrayOf(0f, 0.1f, 0f), 0.3f, 0f, sg.toFloatArray())!!.y, 1e-4f)
        assertEquals(0.003f, ScanFloor.estimate(f.toFloatArray(), floatArrayOf(0f, 0.1f, 0f), 0.3f, 0f)!!.y, 1e-4f)
    }

    /** v0.122.0：確かな点が波打つ面の上にあれば平面にせず、平らな面の上（面の方が波打つ）なら平面にする */
    @Test fun planesFollowPoints() {
        val n = 41; val bump = { x: Float, z: Float -> 0.003f * sin(x * 60f) * cos(z * 60f) }
        val pos = FloatArray(n * n * 3); for (i in 0 until n) for (j in 0 until n) { val x = i * 0.005f; val z = j * 0.005f; pos[(i * n + j) * 3] = x; pos[(i * n + j) * 3 + 1] = bump(x, z); pos[(i * n + j) * 3 + 2] = z }
        val f = ArrayList<Int>(); for (i in 0 until n - 1) for (j in 0 until n - 1) { val a = i * n + j; f += listOf(a, a + 1, a + n, a + 1, a + n + 1, a + n) }
        fun mesh() = Mesh(pos.copyOf(), FloatArray(n * n * 3), IntArray(n * n), FloatArray(n * n) { 1f }, f.toIntArray()).also { ScanSimplify.vertexNormals(it) }
        fun pts(h: (Float, Float) -> Float) = FloatArray(200 * 3).also { for (i in 0 until 200) { val x = 0.01f + 0.18f * ((i * 37) % 200) / 200f; val z = 0.01f + 0.18f * ((i * 91) % 200) / 200f; it[i * 3] = x; it[i * 3 + 1] = h(x, z); it[i * 3 + 2] = z } }
        fun rough(m: Mesh) = (0 until m.vertexCount).maxOf { abs(m.positions[it * 3 + 1]) }
        val none = ScanPlanes.run(mesh()); val flat = ScanPlanes.run(mesh(), pts { _, _ -> 0f }); val rock = ScanPlanes.run(mesh(), pts(bump)); println(none.log + flat.log + rock.log)
        assertTrue(rough(none.mesh) < 0.0015f); assertTrue(rough(flat.mesh) < 0.0015f); assertTrue(rough(rock.mesh) > 0.0025f)
        assertEquals(0.0004, ScanPlanes.triDist2(doubleArrayOf(0.1, 0.02, 0.1), floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f), 0, 3, 6), 1e-9)
        // 床が ARCore の平面より 105 mm 下でも見つける
        val g = FloatArray(900) { i -> val a = (i / 3) * 0.7; when (i % 3) { 0 -> (0.5 * Math.cos(a)).toFloat(); 1 -> -0.105f; else -> (0.5 * Math.sin(a)).toFloat() } }
        assertEquals(-0.105f, ScanFloor.estimate(g, floatArrayOf(0f, 0.1f, 0f), 0.3f, 0f)!!.y, 0.002f)
    }

    /** v0.123.0：三角網は、外接円の中に点がなく、点の範囲を隙間なく覆い、隣が互いを指す */
    @Test fun triangulation() {
        val r = java.util.Random(1); val n = 300; val p = FloatArray(n * 2) { if (it % 2 == 0) r.nextFloat() * 1280 else r.nextFloat() * 720 }; val t = ScanTri(p, 1280, 720); val m = t.tri.size / 3; assertTrue(m > 550)
        for (q in 0 until m) { val a = t.tri[q * 3]; val b = t.tri[q * 3 + 1]; val c = t.tri[q * 3 + 2]; val ax = p[a * 2].toDouble(); val ay = p[a * 2 + 1].toDouble(); val bx = p[b * 2] - ax; val by = p[b * 2 + 1] - ay; val cx = p[c * 2] - ax; val cy = p[c * 2 + 1] - ay; val d = 2 * (bx * cy - by * cx); assertTrue(d > 0)
            val ux = (cy * (bx * bx + by * by) - by * (cx * cx + cy * cy)) / d; val uy = (bx * (cx * cx + cy * cy) - cx * (bx * bx + by * by)) / d; val rr = ux * ux + uy * uy
            assertTrue((0 until n).none { i -> val dx = p[i * 2] - ax - ux; val dy = p[i * 2 + 1] - ay - uy; dx * dx + dy * dy < rr * (1 - 1e-6) - 1e-2 })
            for (k in 0..2) { val o = t.nbr[q * 3 + k]; if (o >= 0) assertTrue((0..2).any { t.nbr[o * 3 + it] == q }) }
            val x = (p[a * 2] + p[b * 2] + p[c * 2]) / 3; val y = (p[a * 2 + 1] + p[b * 2 + 1] + p[c * 2 + 1]) / 3; if (d > 20) assertEquals(q, t.find(x, y)) }
        assertEquals(-1, t.find(-5f, 10f)); assertEquals(0, ScanTri(FloatArray(4), 100, 100).tri.size)
    }

    /** v0.123.0：種の三角網で広げる照合。種にならない点もつながり、記述子の似た遠くの点に取り違えない。関係のない写真はつながない */
    @Test fun matchByTriangles() {
        val r = java.util.Random(3); val n = 1500; val X = List(n) { doubleArrayOf(r.nextDouble() * 1.6 - 0.8, r.nextDouble() - 0.5, 1.5 + 0.3 * Math.sin(it * 0.01) + 0.1 * r.nextDouble()) }
        val base = FloatArray(n * 128) { r.nextFloat() }; for (i in 0 until n) { var l = 0f; for (k in 0 until 128) l += base[i * 128 + k] * base[i * 128 + k]; l = sqrt(l); for (k in 0 until 128) base[i * 128 + k] /= l }
        fun shot(yaw: Double, tx: Double, own: FloatArray?) = ScanMatch.Features(FloatArray(n * 2) { val q = X[it / 2]; val x = Math.cos(yaw) * (q[0] - tx) - Math.sin(yaw) * q[2]; val z = Math.sin(yaw) * (q[0] - tx) + Math.cos(yaw) * q[2]; (if (it % 2 == 0) 900 * x / z + 640 else 900 * q[1] / z + 360).toFloat() }, own ?: FloatArray(n * 128) { base[it] + 0.012f * r.nextGaussian().toFloat() }, 1280, 720)
        val a = shot(0.0, 0.0, null); val b = shot(0.2, 0.3, null); val c = shot(0.0, 0.0, FloatArray(n * 128) { r.nextFloat() * 0.1f })
        val m = ScanMatch.matchFree(listOf(a, b, c), listOf(0 to 1, 0 to 2), 2); assertEquals(1, m.size); val ok = (0 until m[0].m.size / 2).count { m[0].m[it * 2] == m[0].m[it * 2 + 1] }; println("三角網の照合 ${m[0].m.size / 2} 組 正しい $ok")
        assertTrue(m[0].m.size / 2 > 1200); assertTrue(ok > 0.99 * m[0].m.size / 2)
    }

    /** v0.125.0：明るさが同じで色だけの模様・距離が 1.6 倍ちがう写真でも、画素ごとの奥行きが決まる */
    @Test fun depthFromColorAndScale() {
        val r = java.util.Random(5); val n = 160; val tex = FloatArray(n * n) { r.nextFloat() }   // 平面 z=0 の模様（2.5 mm ごと）
        fun hue(x: Float, y: Float): Float { val u = (x / 0.0025f + n / 2f).coerceIn(0f, n - 1.01f); val v = (y / 0.0025f + n / 2f).coerceIn(0f, n - 1.01f); val i = u.toInt(); val j = v.toInt(); val a = u - i; val b = v - j; return (tex[j * n + i] * (1 - a) + tex[j * n + i + 1] * a) * (1 - b) + (tex[(j + 1) * n + i] * (1 - a) + tex[(j + 1) * n + i + 1] * a) * b }
        fun shot(deg: Double, dist: Float): ScanImg { val t = Math.toRadians(deg); val s = sin(t).toFloat(); val c = cos(t).toFloat(); val p = Pose(floatArrayOf(c, 0f, -s, 0f, 1f, 0f, s, 0f, c), floatArrayOf(s * dist, 0f, -c * dist)); val w = 960; val h = 540; val f = 1100f
            val rgb = IntArray(w * h) { i -> val dx = (i % w + .5f - 480) / f; val dy = (i / w + .5f - 270) / f; val x = c * dx - s; val z = s * dx + c; val k = c * dist / z; val q = hue(p.t[0] + k * x, k * dy); val red = (60 + 120 * q).toInt(); val g = ((110 - 0.299f * red) / 0.587f).toInt().coerceIn(0, 255); (red shl 16) or (g shl 8) or 60 }
            return ScanImg(w, h, FloatArray(w * h) { v -> val a = rgb[v]; 0.299f * ((a shr 16) and 255) + 0.587f * ((a shr 8) and 255) + 0.114f * (a and 255) }, rgb, Intrinsics(f, f, 480f, 270f, w, h, 0.5f), p) }
        val c0 = floatArrayOf(0f, 0f, 0f); val cs = listOf(shot(0.0, 0.5f), shot(12.0, 0.8f), shot(-12.0, 0.6f), shot(20.0, 0.5f)).map { ScanDepth.crop(it, c0, 0.16f)!! }; val nb = ScanDepth.neighbors(cs, c0)
        assertEquals(cs[0].k.fx / 0.5f, cs[1].k.fx / 0.8f, 0.02f * cs[0].k.fx / 0.5f)   // 物の上の画素の大きさがそろう
        val (zn, zf) = ScanDepth.range(cs[0], null, c0, 0.16f); val (d, _) = ScanDepth.sweep(cs[0], nb[0].map { cs[it] }, zn, zf); val w = cs[0].w; var ok = 0; var m = 0; for (y in 40 until cs[0].h - 40) for (x in 40 until w - 40) { m++; if (abs(d[y * w + x] - 0.5f) < 0.003f) ok++ }
        println("色だけの模様の奥行き %d / %d".format(ok, m)); assertTrue(ok > 0.9 * m)
        // 特徴点があれば、探す範囲はその前後だけ
        val (a, b) = ScanDepth.range(cs[0], FloatArray(90) { if (it % 3 == 2) 0.01f * (it % 2) else 0.001f * it - 0.04f }, c0, 0.16f); assertTrue(a > 0.45f && b < 0.56f)
    }

    /** v0.125.0：中心の物と、離れた看板・砂利の粒を分ける */
    @Test fun objectInTheMiddle() {
        val t = Tsdf(ScanParams.OBJECT.copy(voxelMinM = 0.005f, voxelMaxM = 0.02f, depthMaxM = 3f), floatArrayOf(0f, 0.2f, 0f), 0.8f); val n = IntArray(3) { t.hi[it] - t.lo[it] + 1 }; val v = t.voxel
        val log = StringBuilder(); assertTrue(ScanObject.mask(t, t.lo, n, floatArrayOf(0f, 0.2f, 0f), 0.5f, 0f, 0.006f, log) == null)
        assertEquals(0.006f, ScanObject.rough(FloatArray(300) { if (it % 3 == 1) 0.0005f else it * 0.001f }, 0f), 1e-6f); assertTrue(ScanObject.rough(FloatArray(300) { if (it % 3 == 1) 0.008f * (it % 2) else it * 0.001f }, 0f) >= 0.006f); assertTrue(v > 0f)
    }

    /** v0.126.0：記述子の直交変換で距離が変わらない、角度の近似が標準の atan2 と合う */
    @Test fun descriptorTransformKeepsDistance() {
        val r = java.util.Random(3); val a = DoubleArray(128) { r.nextDouble() }; val b = DoubleArray(128) { r.nextDouble() }; val x = FloatArray(128); val y = FloatArray(128); ScanSift.compact(a, x); ScanSift.compact(b, y)
        org.junit.Assert.assertEquals((0 until 128).sumOf { (a[it] - b[it]) * (a[it] - b[it]) }, ScanMatch.dist2(x, 0, y, 0, Float.MAX_VALUE).toDouble(), 1e-3)
        repeat(1000) { val u = r.nextGaussian(); val v = r.nextGaussian(); org.junit.Assert.assertEquals(Math.atan2(u, v), ScanSift.atan2f(u, v), 1e-6) } }

    /** v0.126.0：光り方で円柱と六角柱を分ける（まわりの光：なめらかな 3 つの光源、雑音なし） */
    @Test fun glossTellsPrismFromCylinder() {
        fun light(x: Double, y: Double, z: Double) = 0.08 + 0.6 * Math.exp(-((x - .6) * (x - .6) + (y - .7) * (y - .7) + (z + .3) * (z + .3)) / .15) + 0.3 * Math.exp(-((x + .8) * (x + .8) + (y - .3) * (y - .3) + (z - .5) * (z - .5)) / .2) + 0.1 * y * y
        val c = ScanCylinder.Cyl(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(1.0, 0.0, 0.0), 0.0165, -0.08, 0.08, 40, 300.0, 2.0, 0, 0.8, 0.2, 0.8, false); val R = c.r; val ap = R / Math.sqrt(6 * Math.sin(Math.PI / 3) / (2 * Math.PI)) * Math.cos(Math.PI / 6)
        for (six in listOf(false, true)) { val o = ArrayList<Double>(); val d = ArrayList<Double>(); val I = ArrayList<Float>(); val f = ArrayList<Int>()
            for (k in 0 until 40) { val t = 2 * Math.PI * k / 40 * 2.6; val e = 0.35 + 0.8 * k / 40; val p = doubleArrayOf(0.5 * Math.cos(t) * Math.cos(e), 0.5 * Math.sin(e), 0.5 * Math.sin(t) * Math.cos(e))
                for (a in -4..4) for (b in -4..4) { val q = doubleArrayOf(a * 0.015, 0.0, 0.0); val side = ScanSurf.unit(ScanSurf.crossD(c.d, DoubleArray(3) { q[it] - p[it] })); val v = ScanSurf.unit(DoubleArray(3) { q[it] + side[it] * b * 0.003 - p[it] }); var n = DoubleArray(3)
                    if (!six) { val A = v[1] * v[1] + v[2] * v[2]; val B = p[1] * v[1] + p[2] * v[2]; val s = (-B - Math.sqrt(Math.max(0.0, B * B - A * (p[1] * p[1] + p[2] * p[2] - R * R)))) / A; n = ScanSurf.unit(doubleArrayOf(0.0, p[1] + s * v[1], p[2] + s * v[2])) }
                    else { var en = -9e9; for (m in 0..5) { val h = 0.2 + m * Math.PI / 3; val dn = v[1] * Math.cos(h) + v[2] * Math.sin(h); if (dn >= -1e-9) continue; val s = (ap - p[1] * Math.cos(h) - p[2] * Math.sin(h)) / dn; if (s > en) { en = s; n = doubleArrayOf(0.0, Math.cos(h), Math.sin(h)) } } }
                    val w = 2 * (0..2).sumOf { v[it] * n[it] }; val l = light(v[0] - w * n[0], v[1] - w * n[1], v[2] - w * n[2]).toFloat(); for (j in 0..2) { o += p[j]; d += v[j]; I += l }; f += k % 4 } }
            val (round, flat, _) = ScanGloss.section(c, ScanGloss.Rays(o.toDoubleArray(), d.toDoubleArray(), I.toFloatArray(), f.toIntArray())); org.junit.Assert.assertTrue("六角 $six 丸 $round 角 $flat", if (six) flat < round - 1.5 else round < flat - 1.5) } }

    /** v0.129.0：写真ごとに奥の色が変わる膜は削り、測れた球と、色のそろう無地の張り出しは残す */
    @Test fun peelRemovesMembraneOnly() {
        val vx = 0.002f; val n = intArrayOf(64, 40, 40); val lo = intArrayOf(-20, -20, -20); val r = 14; val t = Tsdf(ScanParams.OBJECT.copy(voxelMinM = vx, voxelMaxM = vx, depthMaxM = 3f), floatArrayOf(0.024f, 0f, 0f), 0.16f); val v = t.voxel
        fun xyz(id: Int) = intArrayOf(id % 64 + lo[0], id / 64 % 40 + lo[1], id / 2560 + lo[2])
        fun ball(p: IntArray) = p[0] * p[0] + p[1] * p[1] + p[2] * p[2] < r * r
        fun slab(p: IntArray) = p[0] in 8..34 && Math.abs(p[1]) < 8 && Math.abs(p[2]) < 4
        for (film in listOf(true, false)) {
            val imgs = List(12) { i -> val a = 2 * Math.PI * i / 12; val c = doubleArrayOf(0.4 * Math.cos(a), 0.15, 0.4 * Math.sin(a)); val z = ScanSurf.unit(DoubleArray(3) { -c[it] }); val x = ScanSurf.unit(ScanSurf.crossD(z, doubleArrayOf(0.0, -1.0, 0.0)).let { q -> DoubleArray(3) { -q[it] } }); val y = ScanSurf.crossD(z, x)
                val pose = Pose(FloatArray(9) { q -> (if (q % 3 == 0) x else if (q % 3 == 1) y else z)[q / 3].toFloat() }, FloatArray(3) { c[it].toFloat() }); val back = if (film) (i * 97 % 200 + 20) * 0x10000 + (i * 53 % 200 + 20) * 0x100 + (i * 31 % 200 + 20) else 0x646464
                val rad = 320 * r * v / Math.sqrt(0.4 * 0.4 + 0.15 * 0.15); val rgb = IntArray(320 * 240) { val dx = it % 320 - 160.0; val dy = it / 320 - 120.0; if (dx * dx + dy * dy < rad * rad) 0x646464 else back }
                ScanImg(320, 240, FloatArray(320 * 240), rgb, Intrinsics(320f, 320f, 160f, 120f, 320, 240, 0f), pose) }
            val f = FloatArray(64 * 1600) { val p = xyz(it); if (ball(p) || slab(p)) 2f else -2f }; val extra = f.indices.filter { slab(xyz(it)) && !ball(xyz(it)) }
            ScanPeel.run(f, lo, n, v, -1f, imgs, 2, { ball(xyz(it)) }) { ScanField.writeField(t, f, lo, n); SurfaceNets.extract(t, minWeight = ScanParams.EXTRACT_MIN_WEIGHT) }
            val left = extra.count { f[it] > 0f } / extra.size.toFloat(); println("膜 $film 残り $left ${ScanPeel.lastLog}")
            assertTrue(f.indices.all { !ball(xyz(it)) || f[it] > 0f }); assertTrue("膜 $film 残り $left", if (film) left < 0.4f else left == 1f) } }

    /** v0.131.0：輪郭の内側を空にする削り（球の上半分）は戻し、輪郭を変えない削り（横の浅い穴）は残す */
    @Test fun silhouettesUndoOvercut() {
        val vx = 0.002f; val n = intArrayOf(40, 40, 40); val lo = intArrayOf(-20, -20, -20); val r = 14
        fun xyz(id: Int) = intArrayOf(id % 40 - 20, id / 40 % 40 - 20, id / 1600 - 20)
        val ball = BooleanArray(64000) { val p = xyz(it); p[0] * p[0] + p[1] * p[1] + p[2] * p[2] < r * r }; val before = FloatArray(64000) { if (ball[it]) 2f else -2f }
        val imgs = List(12) { i -> val a = 2 * Math.PI * i / 12; val c = doubleArrayOf(0.4 * Math.cos(a), 0.15, 0.4 * Math.sin(a)); val z = ScanSurf.unit(DoubleArray(3) { -c[it] }); val x = ScanSurf.unit(ScanSurf.crossD(doubleArrayOf(0.0, -1.0, 0.0), z)); val y = ScanSurf.crossD(z, x)
            ScanImg(320, 240, FloatArray(0), IntArray(320 * 240), Intrinsics(320f, 320f, 160f, 120f, 320, 240, 0f), Pose(FloatArray(9) { q -> (if (q % 3 == 0) x else if (q % 3 == 1) y else z)[q / 3].toFloat() }, FloatArray(3) { c[it].toFloat() })) }
        try { ScanSil.lastMasks = imgs.map { ScanSil.project(ball, 40, 40, 40, lo, vx, it) }; ScanSil.lastGood = imgs.indices.toList()
            val half = FloatArray(64000) { if (xyz(it)[1] > 0) -2f else before[it] }; assertTrue(ScanSil.restore(before, half, n, lo, vx, imgs) > 0); assertTrue(half.contentEquals(before))
            val pit = FloatArray(64000) { val p = xyz(it); if (p[0] > 9 && p[1] * p[1] + p[2] * p[2] < 16) -2f else before[it] }; val q = pit.copyOf(); assertTrue(!pit.contentEquals(before)); assertEquals(0, ScanSil.restore(before, pit, n, lo, vx, imgs)); assertTrue(pit.contentEquals(q))
        } finally { ScanSil.lastMasks = null; ScanSil.lastGood = null } }

    /** 球（半径 50 mm）か立方体の面 */
    private fun blob(cube: Boolean): Mesh {
        val na = 48; val nb = 24; val p = ArrayList<Float>(); val f = ArrayList<Int>()
        if (cube) { val n = 12; for (s in 0 until 6) { val b = p.size / 3; val ax = s / 2; val sg = if (s % 2 == 0) 1f else -1f
            for (i in 0..n) for (j in 0..n) { val q = FloatArray(3); q[ax] = 0.05f * sg; q[(ax + 1) % 3] = 0.1f * i / n - 0.05f; q[(ax + 2) % 3] = (0.1f * j / n - 0.05f) * sg; p += q.toList() }
            for (i in 0 until n) for (j in 0 until n) { val a = b + i * (n + 1) + j; f += listOf(a, a + n + 1, a + n + 2, a, a + n + 2, a + 1) } } }
        else { for (j in 0..nb) for (i in 0 until na) { val e = -Math.PI / 2 + Math.PI * j / nb; val a = 2 * Math.PI * i / na; val r = 0.05; p += (r * Math.cos(e) * Math.cos(a)).toFloat(); p += (r * Math.sin(e)).toFloat(); p += (r * Math.cos(e) * Math.sin(a)).toFloat() }
            for (j in 0 until nb) for (i in 0 until na) { val a = j * na + i; val b = j * na + (i + 1) % na; f += listOf(a, a + na, b + na, a, b + na, b) } }
        val nv = p.size / 3; return Mesh(p.toFloatArray(), FloatArray(nv * 3), IntArray(nv), FloatArray(nv) { 1f }, f.toIntArray()) }

    /** v0.132.0：なめらかな曲面を平面の寄せ集めにしない。立方体の 6 面は平面のまま */
    @Test fun smoothBallIsNotPlanes() {
        val ball = blob(false); val r = ScanPlanes.run(ball); println(r.log); assertEquals(0, r.planes.size)
        for (i in 0 until r.mesh.vertexCount) assertEquals(0.05, Math.sqrt((0..2).sumOf { (r.mesh.positions[i * 3 + it] * r.mesh.positions[i * 3 + it]).toDouble() }), 1e-4)
        assertEquals(6, ScanPlanes.run(blob(true)).planes.size) }

    /** v0.132.0：無地の面のならし。細かい波打ちが消え、どの頂点も上限より動かない */
    @Test fun fairSmoothsWithinLimit() {
        val n = 40; val p = FloatArray(n * n * 3); for (i in 0 until n) for (j in 0 until n) { val o = (i * n + j) * 3; p[o] = i * 0.002f; p[o + 1] = 0.0006f * sin(i * 0.9f) * cos(j * 0.9f); p[o + 2] = j * 0.002f }; val was = p.copyOf()
        val m = Mesh(p, FloatArray(p.size), IntArray(n * n), FloatArray(n * n), IntArray(0)); val nb = Array(n * n) { v -> listOf(v / n - 1 to v % n, v / n + 1 to v % n, v / n to v % n - 1, v / n to v % n + 1).filter { it.first in 0 until n && it.second in 0 until n }.map { it.first * n + it.second }.toIntArray() }
        ScanDetail.fair(m, nb, 0.002f); fun rough(q: FloatArray) = (0 until n * n).filter { it / n in 14..25 && it % n in 14..25 }.maxOf { abs(q[it * 3 + 1]) }
        println("ならし ${rough(was)} → ${rough(p)}"); assertTrue(rough(p) < 0.1f * rough(was))
        for (v in 0 until n * n) assertTrue(Math.sqrt((0..2).sumOf { c -> (p[v * 3 + c] - was[v * 3 + c]).toDouble().let { it * it } }) <= ScanDetail.FAIR_MAX * 0.002 + 1e-6) }

    /** v0.133.0：茎が細くて切れた花（離れた塊）も、それぞれの凸包で残す。間の空きは埋めない。小さな切れ端は捨てる */
    @Test fun sliceHullKeepsDetachedFlower() {
        val n = 40; val b = BooleanArray(n * n * n)
        fun at(x: Int, y: Int, z: Int): Int { return (z * n + y) * n + x }
        fun shell(cx: Int, cy: Int, r: Int) { for (z in 0 until n) for (y in 0 until n) for (x in 0 until n) { val d = Math.sqrt(((x - cx) * (x - cx) + (y - cy) * (y - cy) + (z - 20) * (z - 20)).toDouble()); if (abs(d - r) < 0.9) b[at(x, y, z)] = true } }
        shell(12, 10, 8); shell(31, 12, 4); b[at(20, 35, 20)] = true
        val one = ScanField.sliceHull(b, n, n, n, 0); val all = ScanField.sliceHull(b, n, n, n, 0, ScanField.MIN_PART)
        assertTrue(one[at(12, 10, 20)] && !one[at(31, 12, 20)]); assertTrue(all[at(12, 10, 20)] && all[at(31, 12, 20)]); assertTrue(!all[at(24, 12, 20)] && !all[at(20, 35, 20)]) }

    /** v0.133.0：床で切ったあと、床から離れて浮いた塊（茎の切れた花）は残し、床の近くの切れ端は捨てる */
    @Test fun floorCutKeepsFloatingFlower() {
        val p = ArrayList<Float>(); val f = ArrayList<Int>()
        fun sheet(x0: Float, y0: Float, n: Int) { val b = p.size / 3; for (i in 0..n) for (j in 0..n) p += listOf(x0 + i * 0.002f, y0 + j * 0.002f, 0f); for (i in 0 until n) for (j in 0 until n) { val a = b + i * (n + 1) + j; f += listOf(a, a + n + 1, a + n + 2, a, a + n + 2, a + 1) } }
        sheet(0f, 0f, 20); sheet(0.1f, 0.05f, 8); sheet(0.2f, 0.005f, 8); sheet(0.3f, 0.05f, 2); val nv = p.size / 3
        val m = ScanFloor.cut(Mesh(p.toFloatArray(), FloatArray(nv * 3), IntArray(nv), FloatArray(nv), f.toIntArray()), 0f)
        assertEquals((20 * 20 + 8 * 8) * 2, m.triangleCount) }
    /** 島（本体と点を共有しない写真）は確かな点に合わせ直し、裏づけの無い島・本体は動かさない */
    @Test fun islandJoinsSurePointsOnly() {
        val rnd = Random(3); val f = 900.0; val nP = 300; val own = 60
        fun des() = FloatArray(128) { rnd.nextGaussian().toFloat() }.let { v -> val l = sqrt(v.sumOf { (it * it).toDouble() }).toFloat(); FloatArray(128) { v[it] / l } }
        val pts = List(nP + own) { FloatArray(3) { (rnd.nextGaussian() * 0.04).toFloat() } }; val ds = List(nP + own) { des() }
        // 12 枚が本体、12・13 が島（自分だけの点 60 個でつながる）、14 は記述子がでたらめな島
        val pose = List(15) { i -> val a = i * 0.12; val p = floatArrayOf((0.5 * Math.sin(a)).toFloat(), 0.02f, (-0.5 * Math.cos(a)).toFloat()); val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat(); Pose(floatArrayOf(c, 0f, -s, 0f, 1f, 0f, s, 0f, c), p) }
        fun px(q: Pose, x: FloatArray): FloatArray { val c = FloatArray(3); q.toCam(x[0], x[1], x[2], c); return floatArrayOf((f * c[0] / c[2] + 640).toFloat(), (f * c[1] / c[2] + 360).toFloat()) }
        val ids = List(15) { i -> if (i in 12..13) (0 until nP + own).toList() else (0 until nP).toList() }
        val feats = List(15) { i -> ScanMatch.Features(FloatArray(ids[i].size * 2) { px(pose[i], pts[ids[i][it / 2]])[it % 2] + (rnd.nextGaussian() * 0.3).toFloat() }, if (i == 14) FloatArray(nP * 128).also { o -> for (j in 0 until nP) des().copyInto(o, j * 128) } else FloatArray(ids[i].size * 128) { ds[ids[i][it / 128]][it % 128] }, 1280, 720) }
        fun shift(x: FloatArray) = floatArrayOf(x[0] + 0.006f, x[1] - 0.004f, x[2] + 0.01f)
        val obs = List(15) { i -> when (i) { in 0..11 -> (0 until nP).flatMap { listOf(it.toFloat()) + pts[it].toList() }.toFloatArray(); 14 -> FloatArray(0); else -> (nP until nP + own).flatMap { listOf(it.toFloat()) + shift(pts[it]).toList() }.toFloatArray() } }
        val at = pose.mapIndexed { i, q -> if (i >= 12) shift(q.t) else q.t }; val xyz = pts.flatMapIndexed { j, x -> (if (j < nP) x else shift(x)).toList() }.toFloatArray()
        val ba = ScanBA.Result(pose.map { it.r }, at, f, f, 640.0, 360.0, 0.0, 0.0, 0.3, nP + own, "", xyz, obs, FloatArray(nP + own) { 0.001f })
        assertEquals(listOf(12, 2, 1), ScanIsland.groups(obs).map { it.size })
        val r = ScanIsland.join(feats, ba, 1); println(r.log)
        fun off(a: FloatArray, b: FloatArray) = sqrt((0..2).sumOf { ((a[it] - b[it]) * (a[it] - b[it])).toDouble() })
        for (i in 12..13) assertTrue("${off(r.pos[i], pose[i].t)}", off(r.pos[i], pose[i].t) < 0.002)
        for (i in (0..11) + 14) assertEquals(0.0, off(r.pos[i], at[i]), 0.0)
        for (j in 0 until nP + own) assertTrue(off(FloatArray(3) { r.xyz[j * 3 + it] }, pts[j]) < (if (j < nP) 1e-9 else 0.002))
        assertEquals(own * 4, r.obs3d[12].size); assertEquals(r.xyz[nP * 3], r.obs3d[13][1], 0f)
        // 島が無ければ、同じ物を返す
        assertTrue(ScanIsland.join(feats.take(12), ScanBA.Result(ba.rot.take(12), ba.pos.take(12), f, f, 640.0, 360.0, 0.0, 0.0, 0.3, nP, "", xyz, obs.take(12), ba.sigma).also { }, 1).let { it.log.isEmpty() })
    }

    /** まわりの物（新聞）が撮影の途中で動いたとき、新聞に合った写真だけを机と物の側に合わせ直す。動いていなければ何もしない */
    @Test fun sideFollowsObjectNotMovedNewspaper() {
        val rnd = Random(5); val f = 900.0; val nO = 80; val nN = 240; val nP = nO + nN
        fun des() = FloatArray(128) { rnd.nextGaussian().toFloat() }.let { v -> val l = sqrt(v.sumOf { (it * it).toDouble() }).toFloat(); FloatArray(128) { v[it] / l } }
        // 前の nO 個が物と机、残りが物から 20〜30 cm 離れた新聞
        val pts = List(nP) { if (it < nO) floatArrayOf((rnd.nextGaussian() * 0.04).toFloat(), rnd.nextFloat() * 0.08f, (rnd.nextGaussian() * 0.04).toFloat()) else floatArrayOf(rnd.nextFloat() * 0.2f - 0.1f, rnd.nextFloat() * 0.004f, 0.2f + rnd.nextFloat() * 0.1f) }; val ds = List(nP) { des() }
        val pose = List(12) { i -> val a = (i - 6) * 0.08; val t = Math.toRadians(40.0); val fw = doubleArrayOf(-Math.sin(a) * Math.cos(t), -Math.sin(t), Math.cos(a) * Math.cos(t)); val x = doubleArrayOf(Math.cos(a), 0.0, Math.sin(a)); val y = doubleArrayOf(fw[1] * x[2] - fw[2] * x[1], fw[2] * x[0] - fw[0] * x[2], fw[0] * x[1] - fw[1] * x[0])
            Pose(FloatArray(9) { val v = when (it % 3) { 0 -> x; 1 -> y; else -> fw }; v[it / 3].toFloat() }, FloatArray(3) { (-0.6 * fw[it]).toFloat() + (if (it == 2) 0.1f else 0f) }) }
        fun px(q: Pose, x: FloatArray): FloatArray { val c = FloatArray(3); q.toCam(x[0], x[1], x[2], c); return floatArrayOf((f * c[0] / c[2] + 640).toFloat(), (f * c[1] / c[2] + 360).toFloat()) }
        fun off(a: FloatArray, b: FloatArray) = sqrt((0..2).sumOf { ((a[it] - b[it]) * (a[it] - b[it])).toDouble() })
        val xyz = pts.flatMap { it.toList() }.toFloatArray(); val all = (0 until nP).flatMap { listOf(it.toFloat()) + pts[it].toList() }.toFloatArray()
        for (moved in listOf(true, false)) { val mv = if (moved) floatArrayOf(0.006f, 0f, 0.01f) else FloatArray(3)
            // 11 枚目だけ新聞が mv 動いた後。その位置は新聞に合っている（カメラを −mv）。観測は新聞の点だけ
            val feats = List(12) { i -> ScanMatch.Features(FloatArray(nP * 2) { k -> val j = k / 2; val x = pts[j].copyOf(); if (i == 11 && j >= nO) for (a in 0..2) x[a] += mv[a]; px(pose[i], x)[k % 2] + (rnd.nextGaussian() * 0.3).toFloat() }, FloatArray(nP * 128) { ds[it / 128][it % 128] }, 1280, 720) }
            val at = pose.mapIndexed { i, q -> if (i == 11) FloatArray(3) { q.t[it] - mv[it] } else q.t }; val obs = List(12) { if (it == 11 && moved) all.copyOfRange(nO * 4, nP * 4) else all }
            val r = ScanIsland.side(feats, ScanBA.Result(pose.map { it.r }, at, f, f, 640.0, 360.0, 0.0, 0.0, 0.3, nP, "", xyz, obs, FloatArray(nP) { 0.001f }), floatArrayOf(0f, 0.05f, 0f), 0.2f, 1); println(r.log)
            for (i in 0..10) assertEquals(0.0, off(r.pos[i], at[i]), 0.0)
            if (moved) { assertTrue("${off(r.pos[11], pose[11].t)}", off(r.pos[11], pose[11].t) < 0.003); assertTrue((0 until r.obs3d[11].size / 4).all { r.obs3d[11][it * 4] < nO }); assertEquals(nP, r.sigma.size) } else assertEquals(0.0, off(r.pos[11], at[11]), 0.0) }
    }

    /** v0.137.0：探す範囲（0.5〜1 m）より奥にある壁（2 m）の奥行きが、半分の写真で分かる */
    @Test fun depthBehindTheObject() {
        val rnd = java.util.Random(3); val tex = Array(200) { FloatArray(200) { rnd.nextFloat() * 200 + 20 } }
        fun at(x: Float, y: Float): Float { val u = (x + 2f) * 15; val v = (y + 2f) * 15; val i = u.toInt().coerceIn(0, 198); val j = v.toInt().coerceIn(0, 198); val a = u - i; val b = v - j; return (tex[j][i] * (1 - a) + tex[j][i + 1] * a) * (1 - b) + (tex[j + 1][i] * (1 - a) + tex[j + 1][i + 1] * a) * b }
        val imgs = List(5) { k -> val t = floatArrayOf((k - 2) * 0.1f, 0f, 0f); val g = FloatArray(160 * 120) { i -> at(t[0] + (i % 160 + 0.5f - 80) / 150 * 2, (i / 160 + 0.5f - 60) / 150 * 2) }
            ScanImg(160, 120, g, IntArray(g.size) { val c = g[it].toInt(); (c shl 16) or (c shl 8) or c }, Intrinsics(150f, 150f, 80f, 60f, 160, 120), Pose(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), t)) }
        val nb = listOf(imgs[0], imgs[1], imgs[3], imgs[4]); val d = ScanDepth.sweep(imgs[2], nb, 0.5f, 1f); val n0 = d.first.count { it > 1.5f }
        ScanDepth.behind(d, 160, ScanDepth.half(imgs[2]), nb.map { ScanDepth.half(it) }, 1f); val ok = d.first.count { abs(it - 2f) < 0.15f }; println("奥の壁 $n0 → $ok / ${d.first.size}"); assertEquals(0, n0); assertTrue(ok > 0.5 * d.first.size) }

    /** v0.139.0：ARCore の平面より 24 cm 上の、2.2° 傾いた床と 12 mm のマット（生け花 095333）。水平に直し、点の少ない床のほうを選ぶ */
    @Test fun floorUnderRug() { val r = java.util.Random(3); val c = floatArrayOf(0f, 0.4f, 0f); val q = ArrayList<Float>()
        repeat(7000) { k -> val rug = k % 5 != 0; val x = (if (rug) -1.2f else -0.1f) + r.nextFloat() * 1.2f; val z = r.nextFloat() * 2.2f - 1.1f; q += x; q += 0.24f + 0.01f * x - 0.037f * z + (if (rug) 0.012f else 0f) + r.nextGaussian().toFloat() * 0.001f; q += z }
        val p = q.toFloatArray(); val f0 = ScanFloor.estimate(p, c, 0.8f, 0f)!!; assertTrue(f0.y in 0.17f..0.32f)
        val (R, o) = ScanGround.level(p, c, 0.8f, f0.y, StringBuilder())!!; val f = ScanFloor.estimate(ScanGround.turn(R, o, p), c, 0.8f, 0f)!!
        assertEquals(0.24f, f.y, 0.002f); assertEquals(0.012f, f.layer, 0.0025f)
        val (bc, bs) = ScanFloor.grownBox(c, 0.8f, f.y, 0.006f); assertEquals(0.8f, bc[1] + bs / 2, 1e-4f); assertEquals(f.y - 0.006f, bc[1] - bs / 2, 1e-4f) }
}
