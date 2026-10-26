package com.myfilmcamera.ui

import com.myfilmcamera.scan.ScanResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.widthIn
import android.opengl.GLSurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.myfilmcamera.camera.CameraSettings
import com.myfilmcamera.camera.Disp
import com.myfilmcamera.camera.ExposureMode
import com.myfilmcamera.camera.LiveInfo
import com.myfilmcamera.render.MeterInfo
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

internal val Ink = Color(0xFFF2EEE6)
internal val Quiet = Color(0xFFA8A398)
internal val Accent = Color(0xFF6FB6FF)
internal val Body = Color(0xFF161616)
private val BodyEdge = Color(0xFF2E2E2E)
private val Focus = Color(0xFF3CC85A)
private val Rec = Color(0xFFE5483B)
private val Shade = Color(0x99000000)
/** ダイヤルで動かす項目の印 */
private val DialMark = Color(0xFFFFB04C)

/** FUNC・MENUの1項目 */
class FuncItem(
    val name: String,
    val short: String,
    val value: String,
    val options: List<String>,
    val selected: Int,
    /** 一覧で項目名の代わりに出すピクトグラム */
    val icon: Picto? = null,
    /** 選択肢を文字の代わりにピクトグラムで出す（スタイル） */
    val optionIcons: List<Picto>? = null,
    val onSelect: (Int) -> Unit,
)

/** 音量キー（ダイヤル）で動かす対象 */
enum class DialTarget { SHUTTER, EV, ISO }

/** ホイールの上下左右 */
enum class WheelDir { UP, RIGHT, DOWN, LEFT }

/** 操作部の幅。ボタンはすべてこの中（右手の親指が届く範囲）に置く */
private val PanelWidth = 184.dp

/**
 * 撮影画面（横持ち）。
 *  左：映像。撮影情報は映像の上下に重ねる（上：設定・タイムコード・動画、下：Tv・Av・ISO・露出補正）
 *  右：操作部。ボタンはピクトグラムにして小さくまとめ、右手の親指が自然に届く高さ（中央付近）に集める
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
    wheelTarget: DialTarget,
    aeLockOn: Boolean,
    busy: Boolean,
    recording: Boolean,
    recSeconds: Int,
    timecode: String?,
    recLevel: Float,
    micLabel: String?,
    texAspect: Float,
    levelDeg: Float?,
    zoom: Float,
    zoomMin: Float,
    zoomMax: Float,
    onPinch: (Float) -> Unit,
    countdown: Int?,
    message: String?,
    onFuncItem: (Int) -> Unit,
    onFuncSet: () -> Unit,
    onDisp: () -> Unit,
    onMode: (ExposureMode) -> Unit,
    onRec: () -> Unit,
    onPlayback: () -> Unit,
    onNega: () -> Unit,
    onMono: () -> Unit,
    onZoomSet: (Float) -> Unit,
    onEvSet: (Float) -> Unit,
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
    scanOn: Boolean = false,
    scanResult: ScanResult? = null,
    scanInfo: String = "",
    onScan: () -> Unit = {},
    onScanAction: (ScanAction) -> Unit = {},
    calibInfo: String? = null,
) {
    Row(Modifier.fillMaxSize().background(Color.Black)) {
        // 映像は操作部に寄せて置く（余った幅は左端に回す）
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterEnd) {
            val aspect = settings.frameAspect
            LcdArea(
                modifier = Modifier.aspectRatio(aspect.long.toFloat() / aspect.short, matchHeightConstraintsFirst = true),
                glView = glView, live = live, meter = meter, settings = settings,
                aperture = aperture, dialTarget = dialTarget, wheelTarget = wheelTarget, onDialTarget = onDialTarget,
                recording = recording, recSeconds = recSeconds, timecode = timecode, recLevel = recLevel, micLabel = micLabel,
                onNega = onNega, onMono = onMono, aeLockOn = aeLockOn, onDisp = onDisp, onAeLock = onAeLock,
                funcItems = funcItems, funcOpen = funcOpen, funcIndex = funcIndex,
                countdown = countdown, message = message,
                onFuncItem = onFuncItem, onTapPreview = onTapPreview, onLongPressPreview = onLongPressPreview,
                zoom = zoom, onPinch = onPinch, texAspect = texAspect, levelDeg = levelDeg,
                scanOn = scanOn, scanResult = scanResult, scanInfo = scanInfo, onScan = onScan, onScanAction = onScanAction,
                calibInfo = calibInfo,
            )
        }
        Panel(
            modifier = Modifier.width(PanelWidth).fillMaxHeight(),
            live = live, meter = meter, settings = settings, aperture = aperture,
            dialTarget = dialTarget, wheelTarget = wheelTarget, aeLockOn = aeLockOn, busy = busy,
            recording = recording, recSeconds = recSeconds, timecode = timecode, recLevel = recLevel, micLabel = micLabel,
            zoom = zoom, zoomMin = zoomMin, zoomMax = zoomMax,
            funcOpen = funcOpen,
            onMode = onMode, onRec = onRec, onPlayback = onPlayback, onZoomSet = onZoomSet, onEvSet = onEvSet, onDialTarget = onDialTarget,
            onFuncSet = onFuncSet, onDisp = onDisp, onAeLock = onAeLock,
            onWheelStep = onWheelStep, onWheelDir = onWheelDir,
            onHalfPress = onHalfPress, onFullPress = onFullPress, onCancelPress = onCancelPress,
            onMenu = onMenu,
        )
    }
}

// ============================================================ 映像

@Composable
private fun LcdArea(
    modifier: Modifier,
    glView: GLSurfaceView,
    live: LiveInfo,
    meter: MeterInfo,
    settings: CameraSettings,
    aperture: Float?,
    dialTarget: DialTarget,
    wheelTarget: DialTarget,
    onDialTarget: (DialTarget) -> Unit,
    recording: Boolean,
    recSeconds: Int,
    timecode: String?,
    recLevel: Float,
    micLabel: String?,
    onNega: () -> Unit,
    onMono: () -> Unit,
    aeLockOn: Boolean,
    onDisp: () -> Unit,
    onAeLock: () -> Unit,
    funcItems: List<FuncItem>,
    funcOpen: Boolean,
    funcIndex: Int,
    countdown: Int?,
    message: String?,
    onFuncItem: (Int) -> Unit,
    onTapPreview: (Float, Float) -> Unit,
    onLongPressPreview: () -> Unit,
    zoom: Float,
    onPinch: (Float) -> Unit,
    texAspect: Float,
    levelDeg: Float?,
    scanOn: Boolean,
    scanResult: ScanResult?,
    scanInfo: String,
    onScan: () -> Unit,
    onScanAction: (ScanAction) -> Unit,
    calibInfo: String? = null,
) {
    BoxWithConstraints(modifier.clipToBounds()) {
        // シャープネスの校正：中央の枠（測る範囲）と結果
        if (calibInfo != null) {
            val side = minOf(maxWidth, maxHeight) * 0.42f
            Box(Modifier.align(Alignment.Center).size(side).border(2.dp, Accent))
            Text(
                "シャープ校正：枠に白黒の境目を1本、3〜10°傾けて\n" + calibInfo.ifEmpty { "測定中…" } + "\nシャッターで登録",
                color = Ink, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 40.dp)
                    .background(Shade, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        // プレビューは 4:3（動画の電子手ぶれ補正では 16:9）。写る範囲（縦横比）だけを見せるよう、はみ出す分は切り落とす
        val aspect = settings.frameAspect
        val ratio = aspect.long.toFloat() / aspect.short
        val glW: Dp
        val glH: Dp
        if (ratio >= texAspect) { glW = maxWidth; glH = maxWidth / texAspect } else { glH = maxHeight; glW = maxHeight * texAspect }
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
            // 2本指で広げる・つまむ＝ズーム
            .pointerInput(Unit) {
                detectTransformGestures { _, _, zoomChange, _ -> if (zoomChange != 1f) onPinch(zoomChange) }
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

        // 電子水準器（詳細表示のとき）：水平線を傾きに合わせて描く。±1°以内で緑
        if (settings.disp == Disp.FULL && levelDeg != null) {
            val ok = abs(levelDeg) < 1f
            Canvas(Modifier.fillMaxSize()) {
                val c = Offset(size.width / 2, size.height / 2)
                val len = size.width * 0.18f
                val rad = Math.toRadians(levelDeg.toDouble())
                val dx = (kotlin.math.cos(rad) * len).toFloat()
                val dy = (kotlin.math.sin(rad) * len).toFloat()
                val col = if (ok) Focus else Color(0xCCFFFFFF)
                // 基準（水平）の短い目盛りと、傾きを示す線
                drawLine(Color(0x88FFFFFF), Offset(c.x - len - 14f, c.y), Offset(c.x - len - 2f, c.y), 3f)
                drawLine(Color(0x88FFFFFF), Offset(c.x + len + 2f, c.y), Offset(c.x + len + 14f, c.y), 3f)
                drawLine(col, Offset(c.x - dx, c.y - dy), Offset(c.x + dx, c.y + dy), if (ok) 4f else 2.5f)
            }
        }

        // AF枠：タッチAFの位置（センサー全体に対する割合 → 見えている範囲の座標へ）、なければ中央
        if (settings.disp != Disp.NONE) {
            val (fx, fy) = live.afPoint ?: (0.5f to 0.5f)
            val frameW = 64.dp
            val frameH = 48.dp
            Box(
                Modifier
                    .offset(
                        x = glW * fx - (glW - maxWidth) / 2 - frameW / 2,
                        y = glH * fy - (glH - maxHeight) / 2 - frameH / 2,
                    )
                    .size(frameW, frameH)
                    .border(if (live.afLocked) 2.dp else 1.5.dp, if (live.afLocked) Focus else Color(0xDDFFFFFF), RoundedCornerShape(2.dp))
            )
        }

        // 右上：ヒストグラム（詳細表示のとき）
        if (settings.disp == Disp.FULL && meter.histogram.isNotEmpty() && !funcOpen) {
            Histogram(meter.histogram, Modifier.align(Alignment.TopEnd).padding(top = 34.dp, end = 8.dp).size(120.dp, 50.dp))
        }

        // 撮影情報：上に設定・タイムコード・動画、下に露出
        if (settings.disp != Disp.NONE || recording) {
            TopInfo(settings, live.aeLocked, recording, recSeconds, timecode, recLevel, micLabel, zoom, Modifier.align(Alignment.TopStart).fillMaxWidth())
            BottomInfo(live, settings, aperture, dialTarget, wheelTarget, onDialTarget, Modifier.align(Alignment.BottomStart).fillMaxWidth())
        }

        // 読み取り中：中央に枠、読めたら内容と操作
        if (scanOn) {
            if (scanResult == null) ScanGuide(scanInfo, Modifier.align(Alignment.Center))
            else ScanCard(scanResult, onScanAction, Modifier.align(Alignment.Center).padding(horizontal = 24.dp))
        }

        // 右下：読み取り・AEロック・表示の切り替え（いつでも出す）
        Row(Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IconKey(Picto.SCAN, Modifier.size(48.dp, 40.dp), selected = scanOn, onClick = onScan)
            IconKey(Picto.AEL, Modifier.size(48.dp, 40.dp), selected = aeLockOn, onClick = onAeLock)
            IconKey(Picto.DISP, Modifier.size(48.dp, 40.dp), selected = settings.disp != Disp.BASIC, onClick = onDisp)
        }

        // FUNC：右端に項目（右手側）、左端に値を縦に並べる
        if (funcOpen) {
            FuncColumn(funcItems, funcIndex, onFuncItem, Modifier.align(Alignment.CenterEnd).padding(end = 8.dp, bottom = 40.dp))
            funcItems.getOrNull(funcIndex)?.let { item ->
                val filters: (@Composable ColumnScope.() -> Unit)? = if (item.icon == Picto.STYLE) {
                    {
                        FilterToggle(Picto.NEGA, null, settings.nega, Modifier.size(40.dp, 36.dp), onNega)
                        FilterToggle(Picto.MONO, null, settings.mono, Modifier.size(40.dp, 36.dp), onMono)
                    }
                } else null
                FuncOptions(item, Modifier.align(Alignment.CenterStart).padding(start = 8.dp, top = 26.dp, bottom = 30.dp), filters)
            }
        }

        if (countdown != null) {
            Text("$countdown", color = Ink, fontSize = 72.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
        }
        if (message != null) {
            Text(
                message, color = Ink, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 40.dp)
                    .background(Shade, RoundedCornerShape(4.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun FuncColumn(
    items: List<FuncItem>,
    index: Int,
    onItem: (Int) -> Unit,
    modifier: Modifier,
) {
    Column(
        modifier
            .width(IntrinsicSize.Max)
            .background(Color(0xD9000000), RoundedCornerShape(6.dp))
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        items.forEachIndexed { i, item ->
            val sel = i == index
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (sel) Accent.copy(alpha = 0.30f) else Color.Transparent)
                    .border(if (sel) 1.5.dp else 0.dp, if (sel) Accent else Color.Transparent, RoundedCornerShape(4.dp))
                    .clickable { onItem(i) }
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(30.dp)) {
                    if (item.icon != null) Pictogram(item.icon, Quiet, 18.dp)
                    else Text(item.short, color = Quiet, fontSize = 12.sp)
                }
                val oi = item.optionIcons?.getOrNull(item.selected)
                if (oi != null) Pictogram(oi, Ink, 20.dp)
                else Text(item.value, color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

@Composable
private fun FilterToggle(kind: Picto, label: String?, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.height(36.dp).clip(RoundedCornerShape(6.dp))
            .background(if (on) Accent.copy(alpha = 0.3f) else Color(0xFF242424))
            .border(1.dp, if (on) Accent else Color(0xFF3E3E3E), RoundedCornerShape(6.dp))
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Pictogram(kind, if (on) Ink else Quiet, 22.dp)
        if (label != null) Text(" $label", color = if (on) Ink else Quiet, fontSize = 12.sp, maxLines = 1)
    }
}

/**
 * FUNCの値：映像の左端に縦のスライダーで出す。上ほど大きい値（音量キーの上と同じ向き）。
 * つまみを上下にドラッグ、または目盛りをタップして選ぶ。目盛りが多いときは名前を間引いて出す。
 */
@Composable
private fun FuncOptions(item: FuncItem, modifier: Modifier, filters: (@Composable ColumnScope.() -> Unit)? = null) {
    val haptic = LocalHapticFeedback.current
    val n = item.options.size
    // ドラッグ中に値が変わっても、いつも最新の項目（選択位置・反映先）を使う
    val latest by rememberUpdatedState(item)
    // 幅は中身に合わせて最小にする（文字の幅は全角13dp・半角8dpで見積もる）
    fun textW(t: String, sp: Float) = t.sumOf { (if (it.code >= 0x2E80) 13 else 8).toInt() } * sp / 13f
    val sliderW = 16f + 16f + (if (item.optionIcons != null) 22f else item.options.maxOf { textW(it, 13f) })
    val headerW = 20f + 4f + (if (item.optionIcons != null) 24f else textW(item.options.getOrNull(item.selected) ?: "", 16f))
    val panelW = (maxOf(sliderW, headerW, if (filters != null) 40f else 0f) + 12f + 4f).dp
    BoxWithConstraints(modifier.width(panelW).fillMaxHeight().padding(vertical = 8.dp)) {
        // 中身の高さだけの欄（選択肢が少なければ短く、多ければ高さいっぱい）
        val header = if (filters != null) 112.dp else 32.dp
        val sliderH = minOf(maxHeight - header - 10.dp, (n * (if (item.optionIcons != null) 32 else 26) + 20).dp)
        Column(
            Modifier.align(Alignment.CenterStart).fillMaxWidth()
                .background(Color(0xD9000000), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // 見出し：項目のピクトグラム（なければ短い名前）と、いまの値
            Row(Modifier.fillMaxWidth().height(28.dp), verticalAlignment = Alignment.CenterVertically) {
                if (item.icon != null) Pictogram(item.icon, Quiet, 20.dp) else Text(item.short, color = Quiet, fontSize = 12.sp)
                val selIcon = item.optionIcons?.getOrNull(item.selected)
                if (selIcon != null) {
                    Spacer(Modifier.weight(1f))
                    Pictogram(selIcon, Ink, 24.dp)
                } else {
                    Text(
                        item.options.getOrNull(item.selected) ?: "", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                        textAlign = TextAlign.End, modifier = Modifier.weight(1f),
                    )
                }
            }
            // スタイルのときは、重ねるフィルター（ネガ・モノクロ）をスタイルの選択の上に縦に並べる（つまみの列にそろえる）
            if (filters != null) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) { filters() }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // 目盛りの名前：多いときは間引く（選んでいる値と両端は必ず出す）
            val step = if (n <= 9) 1 else (n + 7) / 8
            fun labeled(i: Int) = i == item.selected || i == 0 || i == n - 1 || i % step == 0
            Box(
                Modifier.height(sliderH).weight(1f)
                    .pointerInput(item.name, n) {
                        val pad = 12.dp.toPx()
                        fun indexAt(y: Float): Int {
                            if (n <= 1) return 0
                            val span = size.height - 2 * pad
                            val f = ((size.height - pad - y) / span).coerceIn(0f, 1f)   // 下が 0、上が n-1
                            return Math.round(f * (n - 1))
                        }
                        var last = -1
                        fun pick(y: Float) {
                            val i = indexAt(y)
                            if (i != last) {
                                last = i
                                if (i != latest.selected) {
                                    latest.onSelect(i)
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                        }
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            last = -1
                            pick(down.position.y)
                            down.consume()
                            while (true) {
                                val e = awaitPointerEvent()
                                val c = e.changes.firstOrNull() ?: break
                                if (!c.pressed) break
                                pick(c.position.y)
                                c.consume()
                            }
                        }
                    },
            ) {
                val trackX = 16.dp
                Canvas(Modifier.fillMaxSize()) {
                    val pad = 12.dp.toPx()
                    val x = trackX.toPx()
                    val span = size.height - 2 * pad
                    fun yOf(i: Int) = if (n <= 1) size.height / 2 else size.height - pad - span * i / (n - 1)
                    drawLine(Color(0x66FFFFFF), Offset(x, pad), Offset(x, size.height - pad), 3f)
                    for (i in 0 until n) {
                        val major = labeled(i)
                        drawLine(Color(0x99FFFFFF), Offset(x - (if (major) 9f else 5f), yOf(i)), Offset(x + (if (major) 9f else 5f), yOf(i)), 2f)
                    }
                    if (item.selected in 0 until n) {
                        val y = yOf(item.selected)
                        drawLine(Accent, Offset(x, size.height - pad), Offset(x, y), 5f)
                        drawCircle(Accent, 11.dp.toPx(), Offset(x, y))
                        drawCircle(Color.White, 4.dp.toPx(), Offset(x, y))
                    }
                }
                // 目盛りの名前（つまみの右）
                for (i in 0 until n) {
                    if (!labeled(i)) continue
                    val sel = i == item.selected
                    val frac = if (n <= 1) 0.5f else i.toFloat() / (n - 1)
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val y = maxHeight - 12.dp - (maxHeight - 24.dp) * frac
                        val oi = item.optionIcons?.getOrNull(i)
                        if (oi != null) {
                            // ピクトグラムだけ（選んでいるものは明るく）
                            Pictogram(oi, if (sel) Ink else Quiet, 22.dp, Modifier.offset(x = trackX + 14.dp, y = y - 11.dp))
                        } else {
                            Text(
                                item.options[i], maxLines = 1,
                                color = if (sel) Ink else Quiet, fontSize = if (sel) 13.sp else 12.sp,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.offset(x = trackX + 16.dp, y = y - 9.dp),
                            )
                        }
                    }
                }
            }
            }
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

// ============================================================ 操作部（右）
// 文字は3段だけ：値 16sp（等幅）、ボタン 13sp（太字）、説明 12sp。ボタンの文字は2〜4字にそろえる

private val TValue = 16.sp
private val TKey = 13.sp
private val TCap = 12.sp
/** 露出補正・ズームのゲージの高さ（指で扱いやすい太さ） */
private val GaugeHeight = 52.dp
/** ズームのゲージはさらに太く（空いた高さをすべて使う） */
private val ZoomHeight = 64.dp

@Composable
private fun Panel(
    modifier: Modifier,
    live: LiveInfo,
    meter: MeterInfo,
    settings: CameraSettings,
    aperture: Float?,
    dialTarget: DialTarget,
    wheelTarget: DialTarget,
    aeLockOn: Boolean,
    busy: Boolean,
    recording: Boolean,
    recSeconds: Int,
    timecode: String?,
    recLevel: Float,
    micLabel: String?,
    zoom: Float,
    zoomMin: Float,
    zoomMax: Float,
    funcOpen: Boolean,
    onMode: (ExposureMode) -> Unit,
    onRec: () -> Unit,
    onPlayback: () -> Unit,
    onZoomSet: (Float) -> Unit,
    onEvSet: (Float) -> Unit,
    onDialTarget: (DialTarget) -> Unit,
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
    // 上下に余白を分け、操作は中央付近（親指が自然に届く高さ）に集める
    Column(
        modifier.background(Body).padding(horizontal = 6.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        // モードと再生
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Key("P", Modifier.size(52.dp, 36.dp), selected = settings.mode == ExposureMode.P, enabled = !recording) { onMode(ExposureMode.P) }
            Key("Tv", Modifier.size(52.dp, 36.dp), selected = settings.mode == ExposureMode.TV, enabled = !recording) { onMode(ExposureMode.TV) }
            IconKey(Picto.PLAY, Modifier.size(52.dp, 36.dp), selected = false, enabled = !recording, onClick = onPlayback)
        }
        // 露出補正（タッチ・ドラッグ）
        EvGauge(settings.userEv, active = dialTarget == DialTarget.EV, dial = wheelTarget == DialTarget.EV, onEvSet = onEvSet)
        // 動画（REC）とシャッター。シャッターを右端に
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            RecButton(recording, enabled = !busy, onClick = onRec)
            IconKey(Picto.MENU, Modifier.size(44.dp, 44.dp), selected = false, onClick = onMenu)
            Spacer(Modifier.weight(1f))
            ShutterButton(recording, busy, onHalfPress, onFullPress, onCancelPress)
        }
        // ズーム（全幅のゲージ）
        ZoomGauge(zoom, zoomMin, zoomMax, onZoomSet)
        // ホイール（空いた幅いっぱいに大きく、右寄せ）
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            ControlWheel(148.dp, funcOpen, onWheelStep, onWheelDir, onFuncSet)
        }
    }
}

/** ボタン（すべて同じ形・同じ文字の大きさ） */
@Composable
private fun Key(label: String, modifier: Modifier, selected: Boolean, enabled: Boolean = true, red: Boolean = false, onClick: () -> Unit) {
    val on = if (red) Rec else Accent
    Box(
        modifier.clip(RoundedCornerShape(8.dp))
            .background(if (selected) on.copy(alpha = if (red) 0.9f else 0.3f) else Color(0xFF242424))
            .border(1.dp, if (selected) on else Color(0xFF3E3E3E), RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (enabled) Ink else Color(0xFF666666), fontSize = TKey, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** ピクトグラムのボタン（Key と同じ形） */
@Composable
private fun IconKey(kind: Picto, modifier: Modifier, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(8.dp))
            .background(if (selected) Accent.copy(alpha = 0.3f) else Color(0xFF242424))
            .border(1.dp, if (selected) Accent else Color(0xFF3E3E3E), RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Pictogram(kind, if (enabled) Ink else Color(0xFF666666), 22.dp)
    }
}

/** 読み取りの操作 */
enum class ScanAction { OPEN, COPY, SHARE, CLOSE }

/** 読み取りの目安の枠（四隅のかぎ）と案内 */
@Composable
private fun ScanGuide(info: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(200.dp, 150.dp)) {
            val c = Color(0xDDFFFFFF)
            val l = size.minDimension * 0.18f
            val sw = 3.dp.toPx()
            for ((x, y) in listOf(0f to 0f, size.width to 0f, 0f to size.height, size.width to size.height)) {
                val dx = if (x == 0f) l else -l
                val dy = if (y == 0f) l else -l
                drawLine(c, Offset(x, y), Offset(x + dx, y), sw)
                drawLine(c, Offset(x, y), Offset(x, y + dy), sw)
            }
        }
        Text(
            "QR・バーコード（$info）", color = Ink, fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp).background(Shade, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/** 読み取った内容：種類と中身、右に操作（開く・コピー・共有・閉じる） */
@Composable
private fun ScanCard(r: ScanResult, onAction: (ScanAction) -> Unit, modifier: Modifier) {
    Row(
        modifier.widthIn(max = 520.dp)
            .background(Color(0xEE141414), RoundedCornerShape(8.dp))
            .border(1.dp, Accent, RoundedCornerShape(8.dp))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f, fill = false)) {
            Text(r.label, color = Accent, fontSize = 12.sp)
            Text(r.text, color = Ink, fontSize = 16.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        if (r.openable) IconKey(Picto.OPEN, Modifier.size(44.dp, 40.dp), selected = false) { onAction(ScanAction.OPEN) }
        IconKey(Picto.COPY, Modifier.size(44.dp, 40.dp), selected = false) { onAction(ScanAction.COPY) }
        IconKey(Picto.SHARE, Modifier.size(44.dp, 40.dp), selected = false) { onAction(ScanAction.SHARE) }
        IconKey(Picto.CLOSE, Modifier.size(44.dp, 40.dp), selected = false) { onAction(ScanAction.CLOSE) }
    }
}

/** 動画の録画ボタン：押すたびに開始・停止（停止中は赤丸、録画中は赤い四角） */
@Composable
private fun RecButton(recording: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(50.dp).clip(CircleShape)
            .background(Color(0xFF242424))
            .border(2.dp, if (recording) Rec else Color(0xFF5A5A5A), CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (recording) Box(Modifier.size(20.dp).clip(RoundedCornerShape(3.dp)).background(Rec))
        else Box(Modifier.size(24.dp).clip(CircleShape).background(Rec))
    }
}

/**
 * 露出補正のゲージ：−3〜+3、1/3段。帯全体（印や数値の上も含む）がタッチ・ドラッグの範囲で、
 * 触れた位置の値にする。目盛りは帯の幅いっぱい。
 */
@Composable
private fun EvGauge(ev: Float, active: Boolean, dial: Boolean, onEvSet: (Float) -> Unit) {
    val haptic = LocalHapticFeedback.current
    val latest by rememberUpdatedState(onEvSet)
    Box(
        Modifier.fillMaxWidth().height(GaugeHeight).clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF1C1C1C))
            .border(if (active) 2.dp else 1.dp, if (active) Accent else Color(0xFF3E3E3E), RoundedCornerShape(8.dp))
            .pointerInput(Unit) {
                val edge = 14.dp.toPx()
                fun evAt(x: Float): Float {
                    val unit = (size.width - 2 * edge) / 6f
                    return (Math.round((x - size.width / 2f) / unit * 3f).coerceIn(-9, 9)) / 3f
                }
                var last = Float.NaN
                fun set(x: Float) {
                    val v = evAt(x)
                    if (v != last) { last = v; latest(v); haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    last = Float.NaN
                    set(down.position.x)
                    down.consume()
                    while (true) {
                        val e = awaitPointerEvent()
                        val c = e.changes.firstOrNull() ?: break
                        if (!c.pressed) break
                        set(c.position.x)
                        c.consume()
                    }
                }
            },
    ) {
        // 上段：印と値、下段：目盛り（帯の幅いっぱい）
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Pictogram(Picto.EV, if (dial) DialMark else Quiet, 16.dp)
            Spacer(Modifier.weight(1f))
            Text(
                CameraSettings.evLabel(ev), color = if (dial) DialMark else Ink, fontSize = TValue, fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
            )
        }
        Canvas(Modifier.fillMaxSize()) {
            val edge = 14.dp.toPx()
            val mid = size.width / 2
            val unit = (size.width - 2 * edge) / 6f
            val base = size.height * 0.78f
            for (k in -9..9) {
                val x = mid + k * unit / 3f
                val major = k % 3 == 0
                drawLine(Ink, Offset(x, if (major) size.height * 0.52f else size.height * 0.62f), Offset(x, base), if (major) 2f else 1.2f)
            }
            val x = mid + ev.coerceIn(-3f, 3f) * unit
            drawRect(Accent, Offset(x - 5f, base + 2f), Size(10f, size.height - base - 4f))
        }
    }
}

/** 映像の上の帯：設定（絵作り・WB・測光・セルフ・縦横比）、ズーム、動画（画素数・コマ数）、タイムコード、録画 */
@Composable
private fun TopInfo(
    s: CameraSettings,
    aeLocked: Boolean,
    recording: Boolean,
    recSeconds: Int,
    timecode: String?,
    level: Float,
    micLabel: String?,
    zoom: Float,
    modifier: Modifier,
) {
    Row(
        modifier.background(Brush.verticalGradient(listOf(Color(0xB3000000), Color.Transparent)))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (aeLocked) Pictogram(Picto.AEL, Accent, 16.dp)
        // スタイル：ピクトグラムと名前（ネガ・モノクロが入っていればその印も）
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            Pictogram(styleIconOf(s.tone.id), Ink, 18.dp)
            InfoText(s.tone.name)   // 選んでいるスタイルの名前（ピクトグラムの横に）
            if (s.nega) Pictogram(Picto.NEGA, Ink, 18.dp)
            if (s.mono) Pictogram(Picto.MONO, Ink, 18.dp)
        }
        InfoText(s.wb.label)
        Pictogram(Picto.METER, Ink, 18.dp)
        InfoText(s.metering.label)
        if (s.drive.delaySec > 0 && !recording) { Pictogram(Picto.TIMER, Ink, 16.dp); InfoText(s.drive.label) }
        if (!recording) InfoText(s.aspect.label)
        if (abs(zoom - 1f) > 0.01f) InfoText(String.format(Locale.US, "×%.1f", zoom), mono = true)
        Spacer(Modifier.weight(1f))
        if (recording) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(Rec))
            Text(String.format(Locale.US, "%02d:%02d", recSeconds / 60, recSeconds % 60), color = Rec, fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            if (s.audio) Box(Modifier.width(48.dp)) { LevelMeter(level) }
        }
        InfoText("FHD ${s.videoFps}p" + if (!s.audio) " 音なし" else micLabel?.let { " $it" } ?: "")
        if (timecode != null) InfoText("TC $timecode", mono = true)
    }
}

/** 映像の下の帯：Tv・Av・ISO・露出補正。タップした項目を音量キーで動かす（青い下線）、◎＝ダイヤル */
@Composable
private fun BottomInfo(
    live: LiveInfo,
    s: CameraSettings,
    aperture: Float?,
    target: DialTarget,
    wheel: DialTarget,
    onTarget: (DialTarget) -> Unit,
    modifier: Modifier,
) {
    Row(
        modifier.background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xB3000000))))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val shutterSet = s.mode == ExposureMode.TV
        val setNs = if (s.video) minOf(s.shutterNs, s.frameNs) else s.shutterNs
        ExpoItem("Tv", CameraSettings.shutterLabel(if (shutterSet) setNs else live.exposureTimeNs),
            active = target == DialTarget.SHUTTER, dial = wheel == DialTarget.SHUTTER, enabled = shutterSet) { onTarget(DialTarget.SHUTTER) }
        ExpoItem("Av", "F" + (aperture?.let { String.format(Locale.US, "%.1f", it) } ?: "-"), active = false, dial = false, enabled = false) {}
        // Tv で ISO を固定したときは、その値を上限に自動で動く
        val tvCap = s.mode == ExposureMode.TV && s.iso != null
        ExpoItem(if (s.iso == null) "ISO A" else if (tvCap) "ISO A≤${s.iso}" else "ISO", (if (tvCap) live.iso else s.iso ?: live.iso)?.toString() ?: "-",
            active = target == DialTarget.ISO, dial = wheel == DialTarget.ISO, enabled = true) { onTarget(DialTarget.ISO) }
        ExpoItem("±", CameraSettings.evLabel(s.userEv), active = target == DialTarget.EV, dial = wheel == DialTarget.EV, enabled = true) { onTarget(DialTarget.EV) }
    }
}

@Composable
private fun ExpoItem(caption: String, value: String, active: Boolean, dial: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val col = if (dial) DialMark else Ink
    Row(
        Modifier.clickable(enabled = enabled, onClick = onClick)
            .drawBehind { if (active) drawRect(Accent, Offset(0f, size.height - 3.dp.toPx()), Size(size.width, 2.dp.toPx())) }
            .padding(bottom = 3.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text((if (dial) "◎" else "") + caption, color = if (dial) DialMark else Quiet, fontSize = TCap, modifier = Modifier.padding(end = 4.dp, bottom = 1.dp))
        Text(value, color = col, fontSize = TValue, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, maxLines = 1)
    }
}

@Composable
private fun InfoText(text: String, mono: Boolean = false) =
    Text(text, color = Ink, fontSize = TCap, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default, maxLines = 1)

@Composable
private fun LevelMeter(level: Float) {
    val db = if (level <= 1e-4f) -60f else (20f * kotlin.math.log10(level)).coerceIn(-60f, 0f)
    Canvas(Modifier.size(176.dp, 6.dp)) {
        drawRect(Color(0xFF2A2A2A), size = size)
        val f = (db + 60f) / 60f
        val warn = (54f / 60f) * size.width
        val w = f * size.width
        drawRect(Focus, size = Size(minOf(w, warn), size.height))
        if (w > warn) drawRect(Rec, topLeft = Offset(warn, 0f), size = Size(w - warn, size.height))
    }
}


@Composable
private fun ShutterButton(recording: Boolean, busy: Boolean, onHalf: () -> Unit, onFull: () -> Unit, onCancel: () -> Unit) {
    // 写真のシャッター：押したまま＝半押し（AF・AEロック）、離す＝撮影、指をずらす＝取り消し。録画中は使わない
    val enabled = !busy && !recording
    Box(
        Modifier.size(68.dp).clip(CircleShape)
            .background(Color(0xFF242424))
            .border(2.dp, Color(0xFF5A5A5A), CircleShape)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(onPress = {
                    onHalf()
                    if (tryAwaitRelease()) onFull() else onCancel()
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(52.dp).clip(CircleShape).background(if (enabled) Color(0xFFC9C3B8) else Color(0xFF555555)))
    }
}


/**
 * ズームのゲージ（全幅・最大の太さ）。帯全体がタッチ・ドラッグの範囲で、触れた位置の倍率にする。
 * 左端が W（広角）、右端が T（望遠）。目盛りは対数（2倍ごとに同じ間隔）。
 */
@Composable
private fun ZoomGauge(zoom: Float, zoomMin: Float, zoomMax: Float, onSet: (Float) -> Unit) {
    val latest by rememberUpdatedState(onSet)
    val haptic = LocalHapticFeedback.current
    val lo = kotlin.math.ln(zoomMin.coerceAtLeast(0.1f))
    val hi = kotlin.math.ln(zoomMax.coerceAtLeast(zoomMin + 0.01f))
    Box(
        Modifier.fillMaxWidth().height(ZoomHeight).clip(RoundedCornerShape(8.dp)).background(Color(0xFF1C1C1C))
            .border(1.dp, Color(0xFF3E3E3E), RoundedCornerShape(8.dp))
            .pointerInput(lo, hi) {
                val edge = 14.dp.toPx()
                fun zoomAt(x: Float): Float {
                    val f = ((x - edge) / (size.width - 2 * edge)).coerceIn(0f, 1f)
                    return kotlin.math.exp(lo + (hi - lo) * f)
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    latest(zoomAt(down.position.x))
                    down.consume()
                    var lastStep = -1
                    while (true) {
                        val e = awaitPointerEvent()
                        val c = e.changes.firstOrNull() ?: break
                        if (!c.pressed) break
                        val z = zoomAt(c.position.x)
                        latest(z)
                        // 1倍・2倍・4倍…を越えるたびに触感
                        val step = kotlin.math.floor(kotlin.math.ln(z) / kotlin.math.ln(2f)).toInt()
                        if (lastStep != -1 && step != lastStep) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        lastStep = step
                        c.consume()
                    }
                }
            },
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("W", color = Quiet, fontSize = TKey, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Text(String.format(Locale.US, "×%.1f", zoom), color = Ink, fontSize = TValue, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.weight(1f))
            Text("T", color = Quiet, fontSize = TKey, fontWeight = FontWeight.Bold)
        }
        Canvas(Modifier.fillMaxSize()) {
            val edge = 14.dp.toPx()
            val span = size.width - 2 * edge
            val base = size.height * 0.76f
            drawLine(Color(0x88FFFFFF), Offset(edge, base), Offset(size.width - edge, base), 2f)
            var z = 1f
            while (z <= zoomMax + 0.01f) {
                if (z >= zoomMin - 0.01f) {
                    val x = edge + span * (kotlin.math.ln(z) - lo) / (hi - lo)
                    drawLine(Ink, Offset(x, base - 8f), Offset(x, base + 8f), 2f)
                }
                z *= 2f
            }
            val x = edge + span * ((kotlin.math.ln(zoom) - lo) / (hi - lo)).coerceIn(0f, 1f)
            drawRect(Accent, Offset(x - 5f, base - 12f), Size(10f, 24f))
        }
    }
}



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
                    Offset(size.width / 2 + c * (r - 3f), size.height / 2 + s * (r - 3f)),
                    Offset(size.width / 2 + c * (r * 0.84f), size.height / 2 + s * (r * 0.84f)),
                    2f,
                )
            }
            drawCircle(Color(0xFF171717), r * 0.74f)
        }
        // 上下左右の表示
        val labels = if (funcOpen) listOf("▲", "▶", "▼", "◀") else listOf("", "WB", "", "")
        if (!funcOpen) {
            val pp = diameter * 0.08f
            Pictogram(Picto.EV, Ink, 15.dp, Modifier.align(Alignment.TopCenter).padding(top = pp))
            Pictogram(Picto.TIMER, Ink, 15.dp, Modifier.align(Alignment.BottomCenter).padding(bottom = pp))
            Pictogram(Picto.METER, Ink, 16.dp, Modifier.align(Alignment.CenterStart).padding(start = pp))
        }
        val pad = diameter * 0.07f
        Text(labels[0], color = Ink, fontSize = TCap, modifier = Modifier.align(Alignment.TopCenter).padding(top = pad))
        Text(labels[1], color = Ink, fontSize = TCap, modifier = Modifier.align(Alignment.CenterEnd).padding(end = pad))
        Text(labels[2], color = Ink, fontSize = TCap, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = pad))
        Text(labels[3], color = Ink, fontSize = TCap, modifier = Modifier.align(Alignment.CenterStart).padding(start = pad))
        // 中央：FUNC/SET
        Box(
            Modifier.size(diameter * 0.44f).clip(CircleShape)
                .background(if (funcOpen) Accent.copy(alpha = 0.35f) else Color(0xFF2A2A2A))
                .border(1.5.dp, if (funcOpen) Accent else Color(0xFF555555), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text("SET", color = Ink, fontSize = TCap, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
    }
}


/** スタイルのピクトグラム */
fun styleIconOf(id: String): Picto = when (id) {
    "portrait" -> Picto.PORTRAIT
    "landscape" -> Picto.LANDSCAPE
    "vivid" -> Picto.VIVID
    "print" -> Picto.PRINT
    else -> Picto.STANDARD
}
