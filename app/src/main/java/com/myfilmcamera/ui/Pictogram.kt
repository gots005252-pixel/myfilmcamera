package com.myfilmcamera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 操作部のピクトグラム。文字の代わりに使い、ボタンを小さくまとめる */
enum class Picto {
    PLAY,       // 再生
    MENU,       // メニュー
    DISP,       // 表示の切り替え
    AEL,        // AEロック（キヤノンの ✱）
    NEGA,       // ネガ（フィルムの帯）
    MONO,       // モノクロ（黒・灰・白の3段）
    STYLE,      // スタイル（重ねた写真）
    EV,         // 露出補正（＋／−）
    TIMER,      // セルフタイマー
    METER,      // 測光
    ASPECT,     // 縦横比（枠と四隅）
    // スタイルの選択肢
    PORTRAIT,   // ポートレート（頭と肩）
    STANDARD,   // スタンダード（枠の中に太陽と地平線）
    LANDSCAPE,  // 風景（山）
    VIVID,      // ビビッド（光を放つ太陽）
    PRINT,      // プリント（白い縁のある写真）
    // MENU
    VIDEO,      // 動画（ビデオカメラ）
    FPS,        // コマ数（並んだコマ）
    QUALITY,    // 画質（高さの違う棒）
    CODEC,      // 圧縮方式（チップ）
    STAB,       // 手ぶれ補正（揺れる枠）
    MIC,        // 録音・マイク
    WAVE,       // 音声の処理（波形）
    CLOCK,      // タイムコード
    BT,         // Bluetooth
    NET,        // ネットワーク時刻
    RESET,      // 0に戻す
    PHOTO,      // 写真（カメラ）
    CLOSE,      // 閉じる
    GYRO,       // ジャイロ（回転の矢印）
    FILE,       // 動画の形式（拡張子）
    // 読み取り
    SCAN,       // QR・バーコード（3つの切り出しシンボル）
    COPY,       // コピー（重ねた2枚）
    SHARE,      // 共有（つながった3点）
    OPEN,       // 開く（枠から外への矢印）
    LENS,       // 歪み（樽型に膨らんだ格子）
}

@Composable
fun Pictogram(kind: Picto, color: Color, size: Dp = 22.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { draw(kind, color) }
}

private fun DrawScope.draw(kind: Picto, c: Color) {
    val w = size.width
    val sw = w * 0.09f
    val stroke = Stroke(sw, cap = StrokeCap.Round)
    val mid = Offset(w / 2, w / 2)
    when (kind) {
        Picto.PLAY -> {
            val p = Path().apply {
                moveTo(w * 0.28f, w * 0.18f); lineTo(w * 0.82f, w * 0.5f); lineTo(w * 0.28f, w * 0.82f); close()
            }
            drawPath(p, c)
        }
        Picto.MENU -> for (k in 0..2) {
            val y = w * (0.25f + 0.25f * k)
            drawLine(c, Offset(w * 0.15f, y), Offset(w * 0.85f, y), sw, StrokeCap.Round)
        }
        Picto.DISP -> {
            drawRoundRect(c, Offset(w * 0.1f, w * 0.18f), Size(w * 0.8f, w * 0.64f), CornerRadius(w * 0.08f), style = stroke)
            drawLine(c, Offset(w * 0.25f, w * 0.4f), Offset(w * 0.6f, w * 0.4f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.25f, w * 0.6f), Offset(w * 0.75f, w * 0.6f), sw, StrokeCap.Round)
        }
        Picto.AEL -> for (k in 0..3) {
            val a = (k * PI / 4).toFloat()
            val dx = cos(a) * w * 0.38f
            val dy = sin(a) * w * 0.38f
            drawLine(c, Offset(mid.x - dx, mid.y - dy), Offset(mid.x + dx, mid.y + dy), sw * 1.2f, StrokeCap.Round)
        }
        Picto.NEGA -> {
            // フィルムの帯：枠と、上下の送り穴
            drawRoundRect(c, Offset(w * 0.08f, w * 0.18f), Size(w * 0.84f, w * 0.64f), CornerRadius(w * 0.05f), style = Stroke(sw))
            for (k in 0..3) {
                val x = w * (0.17f + 0.2f * k)
                drawRect(c, Offset(x, w * 0.25f), Size(w * 0.08f, w * 0.08f))
                drawRect(c, Offset(x, w * 0.67f), Size(w * 0.08f, w * 0.08f))
            }
            drawRect(c, Offset(w * 0.28f, w * 0.4f), Size(w * 0.44f, w * 0.2f), style = Stroke(sw * 0.8f))
        }
        Picto.MONO -> {
            // 白・灰・黒の3段
            drawRect(c, Offset(w * 0.1f, w * 0.25f), Size(w * 0.8f, w * 0.5f), style = Stroke(sw))
            drawRect(c.copy(alpha = c.alpha * 0.45f), Offset(w * 0.37f, w * 0.25f), Size(w * 0.27f, w * 0.5f))
            drawRect(c, Offset(w * 0.63f, w * 0.25f), Size(w * 0.27f, w * 0.5f))
        }
        Picto.STYLE -> {
            // 重ねた写真：手前の枠に山、奥は上と右の縁だけ見せる
            drawLine(c, Offset(w * 0.24f, w * 0.18f), Offset(w * 0.9f, w * 0.18f), sw * 0.8f)
            drawLine(c, Offset(w * 0.9f, w * 0.18f), Offset(w * 0.9f, w * 0.68f), sw * 0.8f)
            drawRect(c, Offset(w * 0.1f, w * 0.32f), Size(w * 0.66f, w * 0.52f), style = Stroke(sw))
            val p = Path().apply {
                moveTo(w * 0.14f, w * 0.8f); lineTo(w * 0.34f, w * 0.52f); lineTo(w * 0.48f, w * 0.68f)
                lineTo(w * 0.58f, w * 0.58f); lineTo(w * 0.72f, w * 0.8f); close()
            }
            drawPath(p, c)
        }
        Picto.EV -> {
            // 斜めに割った四角に ＋ と − （キヤノンの露出補正の印）
            drawRect(c, Offset(w * 0.12f, w * 0.12f), Size(w * 0.76f, w * 0.76f), style = Stroke(sw))
            drawLine(c, Offset(w * 0.12f, w * 0.88f), Offset(w * 0.88f, w * 0.12f), sw)
            drawLine(c, Offset(w * 0.22f, w * 0.33f), Offset(w * 0.44f, w * 0.33f), sw)
            drawLine(c, Offset(w * 0.33f, w * 0.22f), Offset(w * 0.33f, w * 0.44f), sw)
            drawLine(c, Offset(w * 0.56f, w * 0.67f), Offset(w * 0.78f, w * 0.67f), sw)
        }
        Picto.TIMER -> {
            val cc = Offset(w / 2, w * 0.56f)
            drawCircle(c, w * 0.32f, cc, style = stroke)
            drawLine(c, Offset(w * 0.42f, w * 0.1f), Offset(w * 0.58f, w * 0.1f), sw, StrokeCap.Round)
            drawLine(c, Offset(w / 2, w * 0.1f), Offset(w / 2, w * 0.24f), sw)
            drawLine(c, cc, Offset(cc.x + w * 0.14f, cc.y - w * 0.14f), sw, StrokeCap.Round)
        }
        Picto.ASPECT -> {
            // 横長の枠と、内側に切り出す範囲の四隅
            drawRect(c, Offset(w * 0.08f, w * 0.22f), Size(w * 0.84f, w * 0.56f), style = Stroke(sw))
            val l = w * 0.26f; val r = w * 0.74f; val t = w * 0.36f; val b = w * 0.64f; val k = w * 0.1f
            drawLine(c, Offset(l, t), Offset(l + k, t), sw); drawLine(c, Offset(l, t), Offset(l, t + k), sw)
            drawLine(c, Offset(r, t), Offset(r - k, t), sw); drawLine(c, Offset(r, t), Offset(r, t + k), sw)
            drawLine(c, Offset(l, b), Offset(l + k, b), sw); drawLine(c, Offset(l, b), Offset(l, b - k), sw)
            drawLine(c, Offset(r, b), Offset(r - k, b), sw); drawLine(c, Offset(r, b), Offset(r, b - k), sw)
        }
        Picto.PORTRAIT -> {
            drawCircle(c, w * 0.17f, Offset(w / 2, w * 0.34f))
            drawArc(c, 180f, 180f, true, Offset(w * 0.18f, w * 0.56f), Size(w * 0.64f, w * 0.6f))
        }
        Picto.STANDARD -> {
            drawRoundRect(c, Offset(w * 0.1f, w * 0.18f), Size(w * 0.8f, w * 0.64f), CornerRadius(w * 0.06f), style = Stroke(sw))
            drawCircle(c, w * 0.09f, Offset(w * 0.64f, w * 0.38f))
            drawLine(c, Offset(w * 0.1f, w * 0.62f), Offset(w * 0.9f, w * 0.62f), sw)
        }
        Picto.LANDSCAPE -> {
            val p = Path().apply {
                moveTo(w * 0.04f, w * 0.82f); lineTo(w * 0.36f, w * 0.3f); lineTo(w * 0.54f, w * 0.58f)
                lineTo(w * 0.68f, w * 0.42f); lineTo(w * 0.96f, w * 0.82f); close()
            }
            drawPath(p, c)
        }
        Picto.VIVID -> {
            drawCircle(c, w * 0.17f, mid)
            for (k in 0 until 8) {
                val a = (k * PI / 4).toFloat()
                drawLine(c, Offset(mid.x + cos(a) * w * 0.28f, mid.y + sin(a) * w * 0.28f),
                    Offset(mid.x + cos(a) * w * 0.44f, mid.y + sin(a) * w * 0.44f), sw, StrokeCap.Round)
            }
        }
        Picto.PRINT -> {
            // 白い縁（下が広い）のある写真
            drawRect(c, Offset(w * 0.16f, w * 0.08f), Size(w * 0.68f, w * 0.84f), style = Stroke(sw))
            drawRect(c, Offset(w * 0.26f, w * 0.18f), Size(w * 0.48f, w * 0.46f))
        }
        Picto.VIDEO -> {
            drawRoundRect(c, Offset(w * 0.06f, w * 0.28f), Size(w * 0.6f, w * 0.44f), CornerRadius(w * 0.06f), style = Stroke(sw))
            val p = Path().apply { moveTo(w * 0.7f, w * 0.5f); lineTo(w * 0.94f, w * 0.32f); lineTo(w * 0.94f, w * 0.68f); close() }
            drawPath(p, c)
        }
        Picto.FPS -> for (k in 0..2) {
            drawRect(c, Offset(w * (0.06f + 0.31f * k), w * 0.32f), Size(w * 0.26f, w * 0.36f), style = Stroke(sw * 0.9f))
        }
        Picto.QUALITY -> for (k in 0..3) {
            val h = w * (0.2f + 0.2f * k)
            drawRect(c, Offset(w * (0.1f + 0.21f * k), w * 0.88f - h), Size(w * 0.14f, h))
        }
        Picto.CODEC -> {
            drawRect(c, Offset(w * 0.26f, w * 0.26f), Size(w * 0.48f, w * 0.48f), style = Stroke(sw))
            for (k in 0..2) {
                val q = w * (0.36f + 0.14f * k)
                drawLine(c, Offset(q, w * 0.1f), Offset(q, w * 0.26f), sw * 0.8f); drawLine(c, Offset(q, w * 0.74f), Offset(q, w * 0.9f), sw * 0.8f)
                drawLine(c, Offset(w * 0.1f, q), Offset(w * 0.26f, q), sw * 0.8f); drawLine(c, Offset(w * 0.74f, q), Offset(w * 0.9f, q), sw * 0.8f)
            }
        }
        Picto.STAB -> {
            drawRect(c, Offset(w * 0.3f, w * 0.26f), Size(w * 0.4f, w * 0.48f), style = Stroke(sw))
            drawArc(c, 120f, 120f, false, Offset(w * 0.04f, w * 0.2f), Size(w * 0.36f, w * 0.6f), style = Stroke(sw * 0.8f))
            drawArc(c, -60f, 120f, false, Offset(w * 0.6f, w * 0.2f), Size(w * 0.36f, w * 0.6f), style = Stroke(sw * 0.8f))
        }
        Picto.MIC -> {
            drawRoundRect(c, Offset(w * 0.36f, w * 0.08f), Size(w * 0.28f, w * 0.48f), CornerRadius(w * 0.14f))
            drawArc(c, 0f, 180f, false, Offset(w * 0.24f, w * 0.3f), Size(w * 0.52f, w * 0.42f), style = Stroke(sw))
            drawLine(c, Offset(w / 2, w * 0.72f), Offset(w / 2, w * 0.9f), sw)
            drawLine(c, Offset(w * 0.34f, w * 0.9f), Offset(w * 0.66f, w * 0.9f), sw, StrokeCap.Round)
        }
        Picto.WAVE -> {
            val ys = floatArrayOf(0.5f, 0.3f, 0.7f, 0.15f, 0.85f, 0.35f, 0.6f, 0.5f)
            for (k in 0 until ys.size - 1) {
                drawLine(c, Offset(w * (0.08f + 0.12f * k), w * ys[k]), Offset(w * (0.08f + 0.12f * (k + 1)), w * ys[k + 1]), sw, StrokeCap.Round)
            }
        }
        Picto.CLOCK -> {
            drawCircle(c, w * 0.38f, mid, style = stroke)
            drawLine(c, mid, Offset(w / 2, w * 0.24f), sw, StrokeCap.Round)
            drawLine(c, mid, Offset(w * 0.68f, w * 0.6f), sw, StrokeCap.Round)
        }
        Picto.BT -> {
            val p = Path().apply {
                moveTo(w * 0.28f, w * 0.3f); lineTo(w * 0.7f, w * 0.68f); lineTo(w * 0.5f, w * 0.88f); lineTo(w * 0.5f, w * 0.12f)
                lineTo(w * 0.7f, w * 0.32f); lineTo(w * 0.28f, w * 0.7f)
            }
            drawPath(p, c, style = Stroke(sw, cap = StrokeCap.Round))
        }
        Picto.NET -> {
            drawCircle(c, w * 0.38f, mid, style = stroke)
            drawOval(c, Offset(w * 0.32f, w * 0.12f), Size(w * 0.36f, w * 0.76f), style = Stroke(sw * 0.8f))
            drawLine(c, Offset(w * 0.12f, w / 2), Offset(w * 0.88f, w / 2), sw * 0.8f)
        }
        Picto.RESET -> {
            drawArc(c, -60f, 300f, false, Offset(w * 0.16f, w * 0.16f), Size(w * 0.68f, w * 0.68f), style = stroke)
            val p = Path().apply { moveTo(w * 0.62f, w * 0.06f); lineTo(w * 0.86f, w * 0.2f); lineTo(w * 0.62f, w * 0.34f); close() }
            drawPath(p, c)
        }
        Picto.PHOTO -> {
            drawRoundRect(c, Offset(w * 0.08f, w * 0.28f), Size(w * 0.84f, w * 0.56f), CornerRadius(w * 0.08f), style = Stroke(sw))
            drawRect(c, Offset(w * 0.34f, w * 0.16f), Size(w * 0.32f, w * 0.12f))
            drawCircle(c, w * 0.16f, Offset(w / 2, w * 0.56f), style = Stroke(sw))
        }
        Picto.GYRO -> {
            drawOval(c, Offset(w * 0.08f, w * 0.3f), Size(w * 0.84f, w * 0.4f), style = Stroke(sw))
            drawLine(c, Offset(w / 2, w * 0.08f), Offset(w / 2, w * 0.92f), sw, StrokeCap.Round)
            val p = Path().apply { moveTo(w * 0.78f, w * 0.62f); lineTo(w * 0.94f, w * 0.56f); lineTo(w * 0.88f, w * 0.72f); close() }
            drawPath(p, c)
        }
        Picto.FILE -> {
            val p = Path().apply {
                moveTo(w * 0.2f, w * 0.08f); lineTo(w * 0.62f, w * 0.08f); lineTo(w * 0.8f, w * 0.26f)
                lineTo(w * 0.8f, w * 0.92f); lineTo(w * 0.2f, w * 0.92f); close()
            }
            drawPath(p, c, style = Stroke(sw))
            val t = Path().apply { moveTo(w * 0.4f, w * 0.42f); lineTo(w * 0.64f, w * 0.58f); lineTo(w * 0.4f, w * 0.74f); close() }
            drawPath(t, c)
        }
        Picto.LENS -> {
            // 外枠を樽型に膨らませ、中に縦横の直線（直すと格子がまっすぐになる）
            val b = w * 0.07f
            val p = Path().apply {
                moveTo(w * 0.15f, w * 0.15f)
                quadraticTo(w * 0.5f, w * 0.15f - b * 2, w * 0.85f, w * 0.15f)
                quadraticTo(w * 0.85f + b * 2, w * 0.5f, w * 0.85f, w * 0.85f)
                quadraticTo(w * 0.5f, w * 0.85f + b * 2, w * 0.15f, w * 0.85f)
                quadraticTo(w * 0.15f - b * 2, w * 0.5f, w * 0.15f, w * 0.15f)
                close()
            }
            drawPath(p, c, style = stroke)
            drawLine(c, Offset(w * 0.5f, w * 0.12f), Offset(w * 0.5f, w * 0.88f), sw * 0.8f)
            drawLine(c, Offset(w * 0.12f, w * 0.5f), Offset(w * 0.88f, w * 0.5f), sw * 0.8f)
        }
        Picto.SCAN -> {
            // QRの切り出しシンボル3つと、右下のモジュール
            for ((x, y) in listOf(0.1f to 0.1f, 0.58f to 0.1f, 0.1f to 0.58f)) {
                drawRect(c, Offset(w * x, w * y), Size(w * 0.32f, w * 0.32f), style = Stroke(sw))
                drawRect(c, Offset(w * (x + 0.1f), w * (y + 0.1f)), Size(w * 0.12f, w * 0.12f))
            }
            drawRect(c, Offset(w * 0.6f, w * 0.6f), Size(w * 0.12f, w * 0.12f))
            drawRect(c, Offset(w * 0.78f, w * 0.78f), Size(w * 0.12f, w * 0.12f))
            drawRect(c, Offset(w * 0.78f, w * 0.6f), Size(w * 0.12f, w * 0.06f))
        }
        Picto.COPY -> {
            drawRoundRect(c, Offset(w * 0.12f, w * 0.12f), Size(w * 0.5f, w * 0.56f), CornerRadius(w * 0.06f), style = stroke)
            drawRoundRect(c, Offset(w * 0.36f, w * 0.32f), Size(w * 0.5f, w * 0.56f), CornerRadius(w * 0.06f), style = stroke)
        }
        Picto.SHARE -> {
            val a = Offset(w * 0.75f, w * 0.2f)
            val b = Offset(w * 0.25f, w * 0.5f)
            val d = Offset(w * 0.75f, w * 0.8f)
            drawLine(c, a, b, sw)
            drawLine(c, b, d, sw)
            for (p in listOf(a, b, d)) drawCircle(c, w * 0.12f, p)
        }
        Picto.OPEN -> {
            val p = Path().apply {
                moveTo(w * 0.45f, w * 0.15f); lineTo(w * 0.15f, w * 0.15f); lineTo(w * 0.15f, w * 0.85f)
                lineTo(w * 0.85f, w * 0.85f); lineTo(w * 0.85f, w * 0.55f)
            }
            drawPath(p, c, style = stroke)
            drawLine(c, Offset(w * 0.45f, w * 0.55f), Offset(w * 0.85f, w * 0.15f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.58f, w * 0.15f), Offset(w * 0.85f, w * 0.15f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.85f, w * 0.15f), Offset(w * 0.85f, w * 0.42f), sw, StrokeCap.Round)
        }
        Picto.CLOSE -> {
            drawLine(c, Offset(w * 0.2f, w * 0.2f), Offset(w * 0.8f, w * 0.8f), sw * 1.3f, StrokeCap.Round)
            drawLine(c, Offset(w * 0.8f, w * 0.2f), Offset(w * 0.2f, w * 0.8f), sw * 1.3f, StrokeCap.Round)
        }
        Picto.METER -> {
            // 枠の中に円と点（評価測光の印）
            drawRoundRect(c, Offset(w * 0.08f, w * 0.2f), Size(w * 0.84f, w * 0.6f), CornerRadius(w * 0.06f), style = Stroke(sw * 0.9f))
            drawCircle(c, w * 0.18f, mid, style = Stroke(sw * 0.9f))
            drawCircle(c, w * 0.05f, mid)
        }
    }
}
