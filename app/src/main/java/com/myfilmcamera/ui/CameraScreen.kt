package com.myfilmcamera.ui

import android.opengl.GLSurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.myfilmcamera.camera.Aspect
import com.myfilmcamera.camera.CameraSettings
import com.myfilmcamera.camera.Disp
import com.myfilmcamera.camera.ExposureMode
import com.myfilmcamera.camera.LiveInfo
import com.myfilmcamera.render.MeterInfo
import kotlin.math.abs

private val Ink = Color(0xFFE8E2D4)
private val Quiet = Color(0xFF9A958B)
private val Accent = Color(0xFF7FB2E5)
private val Panel = Color(0xFF1C1B1A)
private val Line = Color(0xFF3A3834)
private val Focus = Color(0xFF3CC85A)

/** FUNCメニューの1項目 */
class FuncItem(
    val name: String,
    val value: String,
    val options: List<String>,
    val selected: Int,
    val onSelect: (Int) -> Unit,
)

/**
 * 撮影画面（横持ち）。キヤノンのコンデジの操作を下敷きにしている。
 *  左：FUNC項目（現在の設定）。FUNCを開くと選択中の項目の値がプレビュー下端に並ぶ
 *  中央：プレビュー（タップでAF位置、長押しで解除）
 *  右：モード、ホイール代わりの＋−、シャッター（半押し対応）、FUNC、DISP
 */
@Composable
fun CameraScreen(
    glView: GLSurfaceView,
    live: LiveInfo,
    meter: MeterInfo,
    settings: CameraSettings,
    funcItems: List<FuncItem>,
    funcOpen: Boolean,
    funcIndex: Int,
    wheelLabel: String,
    busy: Boolean,
    countdown: Int?,
    message: String?,
    onFuncItem: (Int) -> Unit,
    onFunc: () -> Unit,
    onDisp: () -> Unit,
    onMode: (ExposureMode) -> Unit,
    onWheel: (Int) -> Unit,
    onHalfPress: () -> Unit,
    onFullPress: () -> Unit,
    onCancelPress: () -> Unit,
    onTapPreview: (Float, Float) -> Unit,
    onLongPressPreview: () -> Unit,
    onCapabilities: () -> Unit,
) {
    Row(
        Modifier.fillMaxSize().background(Color.Black).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左：FUNC項目
        Column(
            Modifier.width(104.dp).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
        ) {
            funcItems.forEachIndexed { i, item ->
                FuncChip(item, selected = funcOpen && i == funcIndex) { onFuncItem(i) }
            }
        }

        // 中央：プレビュー
        Box(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
            BoxWithConstraints(Modifier.aspectRatio(4f / 3f, matchHeightConstraintsFirst = true)) {
                AndroidView(factory = { glView }, modifier = Modifier.fillMaxSize())

                // タップ・長押し
                Box(
                    Modifier.fillMaxSize().pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { p -> onTapPreview(p.x / size.width, p.y / size.height) },
                            onLongPress = { onLongPressPreview() },
                        )
                    }
                )

                // 縦横比のマスクとグリッド
                Canvas(Modifier.fillMaxSize()) {
                    val visible = visibleRect(size.width, size.height, settings.aspect)
                    val mask = Color(0xB0000000)
                    if (visible.first.y > 0f) {
                        drawRect(mask, Offset.Zero, Size(size.width, visible.first.y))
                        drawRect(mask, Offset(0f, visible.first.y + visible.second.height),
                            Size(size.width, size.height - visible.first.y - visible.second.height))
                    }
                    if (visible.first.x > 0f) {
                        drawRect(mask, Offset.Zero, Size(visible.first.x, size.height))
                        drawRect(mask, Offset(visible.first.x + visible.second.width, 0f),
                            Size(size.width - visible.first.x - visible.second.width, size.height))
                    }
                    if (settings.disp == Disp.FULL) {
                        val gc = Color(0x66FFFFFF)
                        for (k in 1..2) {
                            val x = visible.first.x + visible.second.width * k / 3f
                            val y = visible.first.y + visible.second.height * k / 3f
                            drawLine(gc, Offset(x, visible.first.y), Offset(x, visible.first.y + visible.second.height), 1f)
                            drawLine(gc, Offset(visible.first.x, y), Offset(visible.first.x + visible.second.width, y), 1f)
                        }
                    }
                }

                // AF枠：タッチAFの位置、なければ中央
                val (fx, fy) = live.afPoint ?: (0.5f to 0.5f)
                val frameW = 64.dp
                val frameH = 48.dp
                Box(
                    Modifier
                        .offset(x = maxWidth * fx - frameW / 2, y = maxHeight * fy - frameH / 2)
                        .size(frameW, frameH)
                        .border(if (live.afLocked) 2.dp else 1.dp, if (live.afLocked) Focus else Color(0xCCFFFFFF), RoundedCornerShape(3.dp))
                )

                if (settings.disp != Disp.NONE) {
                    // 上：モード・トーン・ロック
                    Row(
                        Modifier.align(Alignment.TopStart).padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(settings.mode.label, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(settings.tone.name, color = Ink, fontSize = 13.sp)
                        Text(settings.wb.label, color = Ink, fontSize = 13.sp)
                        if (live.aeLocked) Text("✱ AEロック", color = Accent, fontSize = 13.sp)
                    }
                    // 下：シャッター速度・ISO・露出補正（Mではメーター）
                    Row(
                        Modifier.align(Alignment.BottomCenter).padding(bottom = if (funcOpen) 52.dp else 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(CameraSettings.shutterLabel(live.exposureTimeNs), color = Ink, fontSize = 14.sp)
                        Text("ISO ${live.iso ?: "-"}${if (settings.iso == null) " A" else ""}", color = Ink, fontSize = 14.sp)
                        if (settings.mode == ExposureMode.M) {
                            ExposureScale(meter.offsetEv)
                        } else {
                            Text("${CameraSettings.evLabel(settings.userEv)} EV", color = Ink, fontSize = 14.sp)
                        }
                    }
                }
                if (settings.disp == Disp.FULL && meter.histogram.isNotEmpty()) {
                    Histogram(meter.histogram, Modifier.align(Alignment.TopEnd).padding(8.dp).size(120.dp, 52.dp))
                }

                // FUNC：選択中の項目の値を下端に横並び
                if (funcOpen) {
                    val item = funcItems.getOrNull(funcIndex)
                    if (item != null) {
                        Row(
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                .background(Color(0xCC000000))
                                .horizontalScroll(rememberScrollState())
                                .padding(6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            item.options.forEachIndexed { i, label ->
                                ValueChip(label, selected = i == item.selected) { item.onSelect(i) }
                            }
                        }
                    }
                }

                if (countdown != null) {
                    Text(
                        "$countdown", color = Ink, fontSize = 64.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                if (message != null) {
                    Text(
                        message, color = Ink, fontSize = 12.sp,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 34.dp)
                            .background(Color(0x99000000), RoundedCornerShape(4.dp)).padding(6.dp),
                    )
                }
            }
        }

        // 右：モード・ホイール・シャッター・FUNC・DISP
        Column(
            Modifier.width(112.dp).fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ExposureMode.entries.forEach { m ->
                    SmallChip(m.label, selected = m == settings.mode, modifier = Modifier.width(34.dp)) { onMode(m) }
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                SmallChip("＋", selected = false, modifier = Modifier.fillMaxWidth()) { onWheel(+1) }
                Text(
                    wheelLabel, color = Ink, fontSize = 13.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                SmallChip("−", selected = false, modifier = Modifier.fillMaxWidth()) { onWheel(-1) }
            }
            ShutterButton(busy, onHalfPress, onFullPress, onCancelPress)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallChip("FUNC", selected = funcOpen, modifier = Modifier.width(52.dp), onClick = onFunc)
                SmallChip("DISP", selected = false, modifier = Modifier.width(52.dp), onClick = onDisp)
            }
            Text(
                "機能確認", color = Quiet, fontSize = 11.sp,
                modifier = Modifier.clickable(onClick = onCapabilities).padding(4.dp),
            )
        }
    }
}

/** 4:3 のプレビュー内で、縦横比に応じて見える範囲（左上, 大きさ） */
private fun visibleRect(w: Float, h: Float, aspect: Aspect): Pair<Offset, Size> {
    val ratio = aspect.long.toFloat() / aspect.short
    return if (w / h < ratio) {
        val vh = w / ratio
        Offset(0f, (h - vh) / 2) to Size(w, vh)
    } else {
        val vw = h * ratio
        Offset((w - vw) / 2, 0f) to Size(vw, h)
    }
}

/** シャッター：押したまま＝半押し（AF・AEロック）、離す＝撮影、指をずらす＝取り消し */
@Composable
private fun ShutterButton(busy: Boolean, onHalf: () -> Unit, onFull: () -> Unit, onCancel: () -> Unit) {
    Box(
        Modifier.size(70.dp).clip(CircleShape)
            .border(2.dp, Quiet, CircleShape)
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
            Modifier.size(52.dp).clip(CircleShape)
                .background(if (busy) Quiet else Accent.copy(alpha = 0.35f))
                .border(2.dp, Accent, CircleShape)
        )
    }
}

@Composable
private fun ExposureScale(offsetEv: Float) {
    // −2〜+2 EV の目盛りと現在位置
    Canvas(Modifier.size(110.dp, 18.dp)) {
        val mid = size.width / 2
        val unit = size.width / 4.4f
        for (k in -2..2) {
            val x = mid + k * unit
            drawLine(Ink, Offset(x, size.height * (if (k == 0) 0.1f else 0.35f)), Offset(x, size.height * 0.65f), 1.5f)
        }
        val v = offsetEv.coerceIn(-2.2f, 2.2f)
        val x = mid + v * unit
        drawRect(if (abs(offsetEv) < 0.34f) Focus else Accent, Offset(x - 3f, size.height * 0.7f), Size(6f, size.height * 0.3f))
    }
}

@Composable
private fun Histogram(bins: IntArray, modifier: Modifier) {
    Canvas(modifier.background(Color(0x88000000), RoundedCornerShape(3.dp))) {
        val max = (bins.maxOrNull() ?: 1).coerceAtLeast(1).toFloat()
        val bw = size.width / bins.size
        bins.forEachIndexed { i, v ->
            val h = size.height * (v / max)
            drawRect(Color(0xCCE8E2D4), Offset(i * bw, size.height - h), Size(bw * 0.9f, h))
        }
    }
}

@Composable
private fun FuncChip(item: FuncItem, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().height(44.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) Accent.copy(alpha = 0.18f) else Panel)
            .border(if (selected) 2.dp else 1.dp, if (selected) Accent else Line, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(item.name, color = Quiet, fontSize = 10.sp)
        Text(item.value, color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun ValueChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(36.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) Accent.copy(alpha = 0.22f) else Panel)
            .border(if (selected) 2.dp else 1.dp, if (selected) Accent else Line, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Ink, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun SmallChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(36.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) Accent.copy(alpha = 0.22f) else Panel)
            .border(if (selected) 2.dp else 1.dp, if (selected) Accent else Line, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Ink, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}
