package com.myfilmcamera.ui

import android.opengl.GLSurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.myfilmcamera.camera.CameraSettings
import com.myfilmcamera.camera.Disp
import com.myfilmcamera.camera.ExposureMode
import com.myfilmcamera.camera.LiveInfo
import com.myfilmcamera.render.MeterInfo
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

private val Ink = Color(0xFFF2EEE6)
private val Quiet = Color(0xFFA8A398)
private val Accent = Color(0xFF6FB6FF)
private val Body = Color(0xFF161616)
private val BodyEdge = Color(0xFF2E2E2E)
private val Focus = Color(0xFF3CC85A)
private val Shade = Color(0x99000000)

/** FUNCメニューの1項目 */
class FuncItem(
    val name: String,
    val short: String,
    val value: String,
    val options: List<String>,
    val selected: Int,
    val onSelect: (Int) -> Unit,
)

/** 音量キー（ダイヤル）で動かす対象 */
enum class DialTarget { SHUTTER, EV, ISO }

/** ホイールの上下左右 */
enum class WheelDir { UP, RIGHT, DOWN, LEFT }

/**
 * 撮影画面（横持ち）。キヤノンのコンデジの背面を下敷きにしている。
 *  左：液晶（プレビューを高さいっぱいに。情報は映像の上に重ねる）
 *  右：背面の操作部（シャッター、モード、コントロールホイール＋FUNC/SET、DISP、AEロック）
 */
@Composable
fun CameraScreen(
    glView: GLSurfaceView,
    live: LiveInfo,
    meter: MeterInfo,
    settings: CameraSettings,
    aperture: Float?,
    funcItems: List<FuncItem>,
    funcOpen: Boolean,
    funcIndex: Int,
    dialTarget: DialTarget,
    aeLockOn: Boolean,
    busy: Boolean,
    countdown: Int?,
    message: String?,
    onFuncItem: (Int) -> Unit,
    onFuncSet: () -> Unit,
    onDisp: () -> Unit,
    onMode: (ExposureMode) -> Unit,
    onDialTarget: (DialTarget) -> Unit,
    onWheelStep: (Int) -> Unit,
    onWheelDir: (WheelDir) -> Unit,
    onAeLock: () -> Unit,
    onHalfPress: () -> Unit,
    onFullPress: () -> Unit,
    onCancelPress: () -> Unit,
    onTapPreview: (Float, Float) -> Unit,
    onLongPressPreview: () -> Unit,
    onMenu: () -> Unit,
) {
    Row(Modifier.fillMaxSize().background(Color.Black)) {
        val ratio = settings.aspect.long.toFloat() / settings.aspect.short
        LcdArea(
            modifier = Modifier.fillMaxHeight().aspectRatio(ratio, matchHeightConstraintsFirst = true),
            glView = glView, live = live, meter = meter, settings = settings, aperture = aperture,
            funcItems = funcItems, funcOpen = funcOpen, funcIndex = funcIndex, dialTarget = dialTarget,
            countdown = countdown, message = message,
            onFuncItem = onFuncItem, onDialTarget = onDialTarget,
            onTapPreview = onTapPreview, onLongPressPreview = onLongPressPreview,
        )
        BackPanel(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            settings = settings, funcOpen = funcOpen, aeLockOn = aeLockOn, busy = busy,
            onMode = onMode, onFuncSet = onFuncSet, onDisp = onDisp, onAeLock = onAeLock,
            onWheelStep = onWheelStep, onWheelDir = onWheelDir,
            onHalfPress = onHalfPress, onFullPress = onFullPress, onCancelPress = onCancelPress,
            onMenu = onMenu,
        )
    }
}

// ============================================================ 液晶

@Composable
private fun LcdArea(
    modifier: Modifier,
    glView: GLSurfaceView,
    live: LiveInfo,
    meter: MeterInfo,
    settings: CameraSettings,
    aperture: Float?,
    funcItems: List<FuncItem>,
    funcOpen: Boolean,
    funcIndex: Int,
    dialTarget: DialTarget,
    countdown: Int?,
    message: String?,
    onFuncItem: (Int) -> Unit,
    onDialTarget: (DialTarget) -> Unit,
    onTapPreview: (Float, Float) -> Unit,
    onLongPressPreview: () -> Unit,
) {
    BoxWithConstraints(modifier.clipToBounds()) {
        // センサーは 4:3。写る範囲（縦横比）だけを見せるよう、はみ出す分は切り落とす
        val ratio = settings.aspect.long.toFloat() / settings.aspect.short
        val glW: Dp
        val glH: Dp
        if (ratio >= 4f / 3f) { glW = maxWidth; glH = maxWidth * 3f / 4f } else { glH = maxHeight; glW = maxHeight * 4f / 3f }
        AndroidView(
            factory = { glView },
            modifier = Modifier.align(Alignment.Center).requiredSize(glW, glH),
        )

        // タップ＝AF位置、長押し＝解除。座標は 4:3 のセンサー全体に対する割合で渡す
        Box(
            Modifier.fillMaxSize().pointerInput(ratio) {
                detectTapGestures(
                    onTap = { p ->
                        val gw = glW.toPx()
                        val gh = glH.toPx()
                        val x = (p.x + (gw - size.width) / 2) / gw
                        val y = (p.y + (gh - size.height) / 2) / gh
                        onTapPreview(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
                    },
                    onLongPress = { onLongPressPreview() },
                )
            }
        )

        if (settings.disp == Disp.FULL) {
            Canvas(Modifier.fillMaxSize()) {
                val gc = Color(0x55FFFFFF)
                for (k in 1..2) {
                    drawLine(gc, Offset(size.width * k / 3, 0f), Offset(size.width * k / 3, size.height), 1f)
                    drawLine(gc, Offset(0f, size.height * k / 3), Offset(size.width, size.height * k / 3), 1f)
                }
            }
        }

        // AF枠：タッチAFの位置（センサー全体に対する割合 → 見えている範囲の座標へ）、なければ中央
        val (fx, fy) = live.afPoint ?: (0.5f to 0.5f)
        val frameW = 70.dp
        val frameH = 52.dp
        Box(
            Modifier
                .offset(
                    x = glW * fx - (glW - maxWidth) / 2 - frameW / 2,
                    y = glH * fy - (glH - maxHeight) / 2 - frameH / 2,
                )
                .size(frameW, frameH)
                .border(if (live.afLocked) 2.dp else 1.5.dp, if (live.afLocked) Focus else Color(0xDDFFFFFF), RoundedCornerShape(2.dp))
        )

        if (settings.disp != Disp.NONE || funcOpen) {
            // 左上：モード、トーン、AEロック
            Row(
                Modifier.align(Alignment.TopStart).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier.border(1.5.dp, Ink, RoundedCornerShape(3.dp)).padding(horizontal = 6.dp, vertical = 1.dp)
                ) { Text(settings.mode.label, color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                Text(settings.tone.name, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                if (live.aeLocked) Text("✱", color = Accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }

            // 左端：設定の一覧（FUNCを開くとメニューになる）
            FuncColumn(
                funcItems, funcOpen, funcIndex, onFuncItem,
                Modifier.align(Alignment.CenterStart).padding(start = 8.dp, top = 40.dp, bottom = 56.dp),
            )

            // 右上：ヒストグラム
            if (settings.disp == Disp.FULL && meter.histogram.isNotEmpty()) {
                Histogram(meter.histogram, Modifier.align(Alignment.TopEnd).padding(10.dp).size(132.dp, 56.dp))
            }

            // 下端：撮影情報（タップした項目を音量キーで動かす）
            ExposureBar(
                live, meter, settings, aperture, dialTarget, onDialTarget,
                Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            )
        }

        // FUNC：選んでいる項目の値を下端の上に横並び（項目名つき）
        if (funcOpen) {
            funcItems.getOrNull(funcIndex)?.let { item ->
                FuncOptions(item, Modifier.align(Alignment.BottomStart).padding(start = 120.dp, end = 10.dp, bottom = 58.dp))
            }
        }

        if (countdown != null) {
            Text("$countdown", color = Ink, fontSize = 72.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
        }
        if (message != null) {
            Text(
                message, color = Ink, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 46.dp)
                    .background(Shade, RoundedCornerShape(4.dp)).padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
private fun FuncColumn(items: List<FuncItem>, open: Boolean, index: Int, onItem: (Int) -> Unit, modifier: Modifier) {
    Column(
        modifier
            .width(if (open) 104.dp else 76.dp)
            .background(if (open) Color(0xCC000000) else Color.Transparent, RoundedCornerShape(6.dp))
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items.forEachIndexed { i, item ->
            val sel = open && i == index
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (sel) Accent.copy(alpha = 0.30f) else Color.Transparent)
                    .border(if (sel) 1.5.dp else 0.dp, if (sel) Accent else Color.Transparent, RoundedCornerShape(4.dp))
                    .clickable { onItem(i) }
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (open) {
                    Text(item.short, color = Quiet, fontSize = 10.sp, modifier = Modifier.width(30.dp))
                }
                Text(
                    item.value, color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    modifier = Modifier.background(if (open) Color.Transparent else Shade, RoundedCornerShape(3.dp))
                        .padding(horizontal = if (open) 0.dp else 4.dp),
                )
            }
        }
    }
}

@Composable
private fun FuncOptions(item: FuncItem, modifier: Modifier) {
    Column(modifier.background(Color(0xCC000000), RoundedCornerShape(6.dp)).padding(8.dp)) {
        Text("${item.name}：${item.options.getOrNull(item.selected) ?: ""}", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        // 選択中の前後が見えるよう、中央付近を切り出して並べる（音量キー・ホイールで移動）
        val n = item.options.size
        val window = 7
        val start = (item.selected - window / 2).coerceIn(0, (n - window).coerceAtLeast(0))
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (start > 0) Text("‹", color = Quiet, fontSize = 18.sp)
            for (i in start until minOf(n, start + window)) {
                val sel = i == item.selected
                Box(
                    Modifier.height(32.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (sel) Accent.copy(alpha = 0.35f) else Color(0x33FFFFFF))
                        .border(if (sel) 2.dp else 0.dp, if (sel) Accent else Color.Transparent, RoundedCornerShape(4.dp))
                        .clickable { item.onSelect(i) }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(item.options[i], color = Ink, fontSize = 13.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal)
                }
            }
            if (start + window < n) Text("›", color = Quiet, fontSize = 18.sp)
        }
    }
}

/** 下端の撮影情報：シャッター速度・F値・露出レベル・ISO。選ばれている項目を音量キーで動かす */
@Composable
private fun ExposureBar(
    live: LiveInfo,
    meter: MeterInfo,
    s: CameraSettings,
    aperture: Float?,
    target: DialTarget,
    onTarget: (DialTarget) -> Unit,
    modifier: Modifier,
) {
    Row(
        modifier
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        val shutterSet = s.mode != ExposureMode.P
        BarItem(
            label = CameraSettings.shutterLabel(if (shutterSet) s.shutterNs else live.exposureTimeNs),
            active = target == DialTarget.SHUTTER, enabled = shutterSet,
        ) { onTarget(DialTarget.SHUTTER) }
        BarItem(label = "F${aperture?.let { "%.1f".format(it) } ?: "-"}", active = false, enabled = false) {}
        Box(
            Modifier.clip(RoundedCornerShape(4.dp))
                .border(if (target == DialTarget.EV) 2.dp else 0.dp, if (target == DialTarget.EV) Accent else Color.Transparent, RoundedCornerShape(4.dp))
                .clickable { onTarget(DialTarget.EV) }
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            // Pの露出補正、Tvの露出補正、Mの露出メーターを、同じ目盛りで示す
            val v = if (s.mode == ExposureMode.M) meter.offsetEv else s.userEv
            LevelScale(v, s.mode == ExposureMode.M)
        }
        BarItem(
            label = "ISO ${if (s.iso == null) "AUTO" else s.iso.toString()}",
            sub = if (s.iso == null) live.iso?.toString() else null,
            active = target == DialTarget.ISO, enabled = true,
        ) { onTarget(DialTarget.ISO) }
    }
}

@Composable
private fun BarItem(label: String, active: Boolean, enabled: Boolean, sub: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(4.dp))
            .border(if (active) 2.dp else 0.dp, if (active) Accent else Color.Transparent, RoundedCornerShape(4.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(label, color = if (enabled) Ink else Quiet, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
        if (sub != null) Text(" $sub", color = Quiet, fontSize = 12.sp)
    }
}

/** キヤノンの露出レベル表示：−2〜+2、1/3段の目盛り */
@Composable
private fun LevelScale(ev: Float, meterMode: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            if (meterMode) "露出 ${CameraSettings.evLabel(ev)}" else "補正 ${CameraSettings.evLabel(ev)}",
            color = Ink, fontSize = 11.sp,
        )
        Canvas(Modifier.size(150.dp, 18.dp)) {
            val mid = size.width / 2
            val unit = (size.width - 16f) / 4f
            for (k in -6..6) {
                val x = mid + k * unit / 3f
                val major = k % 3 == 0
                drawLine(Ink, Offset(x, size.height * (if (major) 0.15f else 0.4f)), Offset(x, size.height * 0.62f), if (major) 2f else 1.2f)
            }
            val v = ev.coerceIn(-2.2f, 2.2f)
            val x = mid + v * unit
            val c = if (meterMode && abs(ev) < 0.34f) Focus else Accent
            drawRect(c, Offset(x - 4f, size.height * 0.68f), Size(8f, size.height * 0.32f))
        }
    }
}

@Composable
private fun Histogram(bins: IntArray, modifier: Modifier) {
    Canvas(modifier.background(Shade, RoundedCornerShape(3.dp))) {
        val max = (bins.maxOrNull() ?: 1).coerceAtLeast(1).toFloat()
        val bw = size.width / bins.size
        bins.forEachIndexed { i, v ->
            val h = size.height * (v / max)
            drawRect(Color(0xCCF2EEE6), Offset(i * bw, size.height - h), Size(bw * 0.9f, h))
        }
    }
}

// ============================================================ 背面の操作部

@Composable
private fun BackPanel(
    modifier: Modifier,
    settings: CameraSettings,
    funcOpen: Boolean,
    aeLockOn: Boolean,
    busy: Boolean,
    onMode: (ExposureMode) -> Unit,
    onFuncSet: () -> Unit,
    onDisp: () -> Unit,
    onAeLock: () -> Unit,
    onWheelStep: (Int) -> Unit,
    onWheelDir: (WheelDir) -> Unit,
    onHalfPress: () -> Unit,
    onFullPress: () -> Unit,
    onCancelPress: () -> Unit,
    onMenu: () -> Unit,
) {
    BoxWithConstraints(modifier.background(Body).padding(horizontal = 10.dp, vertical = 8.dp)) {
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // 上：モードとシャッター（実機の上面の位置）
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                ModeDial(settings.mode, onMode)
                ShutterButton(busy, onHalfPress, onFullPress, onCancelPress)
            }

            // 中：コントロールホイール＋FUNC/SET
            val wheel = min(min(maxWidth, maxHeight * 0.48f), 176.dp)
            ControlWheel(wheel, funcOpen, onWheelStep, onWheelDir, onFuncSet)

            // 下：DISP・AEロック・MENU
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundKey("DISP", active = settings.disp != Disp.BASIC, onClick = onDisp)
                RoundKey("✱", active = aeLockOn, onClick = onAeLock)
                RoundKey("MENU", active = false, onClick = onMenu)
            }
        }
    }
}

@Composable
private fun ModeDial(mode: ExposureMode, onMode: (ExposureMode) -> Unit) {
    Column(
        Modifier.border(1.dp, BodyEdge, RoundedCornerShape(8.dp)).padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        ExposureMode.entries.forEach { m ->
            val sel = m == mode
            Box(
                Modifier.size(44.dp, 26.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (sel) Ink else Color.Transparent)
                    .clickable { onMode(m) },
                contentAlignment = Alignment.Center,
            ) {
                Text(m.label, color = if (sel) Body else Quiet, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** シャッター：押したまま＝半押し（AF・AEロック）、離す＝撮影、指をずらす＝取り消し */
@Composable
private fun ShutterButton(busy: Boolean, onHalf: () -> Unit, onFull: () -> Unit, onCancel: () -> Unit) {
    Box(
        Modifier.size(80.dp).clip(CircleShape)
            .background(Color(0xFF242424))
            .border(2.dp, Color(0xFF5A5A5A), CircleShape)
            .pointerInput(busy) {
                if (busy) return@pointerInput
                detectTapGestures(onPress = {
                    onHalf()
                    if (tryAwaitRelease()) onFull() else onCancel()
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(58.dp).clip(CircleShape)
                .background(if (busy) Color(0xFF555555) else Color(0xFFC9C3B8))
        )
    }
}

/**
 * コントロールホイール。輪をなぞって回す（約20°で1目盛り、触感つき）。
 * 上下左右をタップ：FUNC中は項目・値の移動、それ以外は各機能へのショートカット。中央＝FUNC/SET。
 */
@Composable
private fun ControlWheel(
    diameter: Dp,
    funcOpen: Boolean,
    onStep: (Int) -> Unit,
    onDir: (WheelDir) -> Unit,
    onCenter: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    var angle by remember { mutableFloatStateOf(0f) }   // 見た目の回転 [deg]
    var acc by remember { mutableFloatStateOf(0f) }     // 目盛りに満たない回転 [rad]
    val stepRad = (20.0 * PI / 180.0).toFloat()

    Box(
        Modifier.size(diameter)
            .pointerInput(Unit) {
                var last = 0f
                detectDragGestures(
                    onDragStart = { p ->
                        last = atan2(p.y - size.height / 2f, p.x - size.width / 2f)
                        acc = 0f
                    },
                    onDrag = { change, _ ->
                        val p = change.position
                        val a = atan2(p.y - size.height / 2f, p.x - size.width / 2f)
                        var d = a - last
                        if (d > PI) d -= (2 * PI).toFloat()
                        if (d < -PI) d += (2 * PI).toFloat()
                        last = a
                        acc += d
                        angle += Math.toDegrees(d.toDouble()).toFloat()
                        while (acc >= stepRad) { acc -= stepRad; onStep(+1); haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                        while (acc <= -stepRad) { acc += stepRad; onStep(-1); haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                        change.consume()
                    },
                )
            }
            .pointerInput(funcOpen) {
                detectTapGestures { p ->
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val r = hypot(p.x - cx, p.y - cy)
                    if (r < size.width * 0.22f) { onCenter(); return@detectTapGestures }
                    val a = Math.toDegrees(atan2((p.y - cy).toDouble(), (p.x - cx).toDouble()))
                    val dir = when {
                        a in -135.0..-45.0 -> WheelDir.UP
                        a in -45.0..45.0 -> WheelDir.RIGHT
                        a in 45.0..135.0 -> WheelDir.DOWN
                        else -> WheelDir.LEFT
                    }
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onDir(dir)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // 輪（刻みが回る）
        Canvas(Modifier.fillMaxSize().rotate(angle)) {
            val r = size.minDimension / 2f
            drawCircle(Color(0xFF202020), r)
            drawCircle(Color(0xFF3C3C3C), r - 1f, style = Stroke(2f))
            for (k in 0 until 36) {
                val t = (k * 10.0 * PI / 180.0).toFloat()
                val c = kotlin.math.cos(t)
                val s = kotlin.math.sin(t)
                drawLine(
                    Color(0xFF4A4A4A),
                    Offset(size.width / 2 + c * (r - 4f), size.height / 2 + s * (r - 4f)),
                    Offset(size.width / 2 + c * (r * 0.80f), size.height / 2 + s * (r * 0.80f)),
                    2f,
                )
            }
            drawCircle(Color(0xFF171717), r * 0.62f)
        }
        // 上下左右の表示
        val labels = if (funcOpen) listOf("▲", "▶", "▼", "◀") else listOf("±", "WB", "⏱", "測光")
        Text(labels[0], color = Ink, fontSize = 12.sp, modifier = Modifier.align(Alignment.TopCenter).padding(top = diameter * 0.2f))
        Text(labels[1], color = Ink, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterEnd).padding(end = diameter * 0.2f))
        Text(labels[2], color = Ink, fontSize = 12.sp, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = diameter * 0.2f))
        Text(labels[3], color = Ink, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterStart).padding(start = diameter * 0.17f))
        // 中央：FUNC/SET
        Box(
            Modifier.size(diameter * 0.38f).clip(CircleShape)
                .background(if (funcOpen) Accent.copy(alpha = 0.35f) else Color(0xFF2A2A2A))
                .border(1.5.dp, if (funcOpen) Accent else Color(0xFF555555), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text("FUNC\nSET", color = Ink, fontSize = 11.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, lineHeight = 12.sp)
        }
    }
}

@Composable
private fun RoundKey(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp, 34.dp)
            .clip(RoundedCornerShape(17.dp))
            .background(if (active) Accent.copy(alpha = 0.3f) else Color(0xFF242424))
            .border(1.dp, if (active) Accent else Color(0xFF444444), RoundedCornerShape(17.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Ink, fontSize = if (label.length > 2) 11.sp else 16.sp, fontWeight = FontWeight.Bold)
    }
}
