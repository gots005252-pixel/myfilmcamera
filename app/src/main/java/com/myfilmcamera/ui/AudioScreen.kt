package com.myfilmcamera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.myfilmcamera.audio.dsp.AudioParams
import com.myfilmcamera.audio.dsp.MonitorMode
import com.myfilmcamera.audio.dsp.AudioProcessing
import com.myfilmcamera.audio.dsp.AudioScene
import com.myfilmcamera.audio.dsp.NoiseMode
import com.myfilmcamera.audio.dsp.StereoMode
import com.myfilmcamera.audio.dsp.WindMode
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** 音声の画面に渡す状態 */
class AudioUi(
    val params: AudioParams,
    /** 録音：0 = なし、1 = 自動、2 = 内蔵、3 = 外部 */
    val micIndex: Int,
    /** つないでいる USB・有線の機器の役割（0 = マイク、1 = 聞く用）。null = つないでいない */
    val usbRole: Int?,
    val recording: Boolean,
    /** つながっているイヤホン（null = なし） */
    val headphones: String?,
    /** いまイヤホンに鳴らしている */
    val monitorOn: Boolean = false,
    /** マイクからイヤホンまでの遅れ [ms] */
    val monitorLatencyMs: Int = 0,
    /** モニターの状態（鳴らないときの手がかり） */
    val monitorState: String = "",
    val testing: Boolean,
    val meter: AudioMeterUi?,
    val zoom01: Float,
    /** 右端に出す状態（音源・機器・学習など） */
    val status: List<Pair<String, String>>,
    /** いま掛かっている音量 [dB]（自動のとき、つまみに出す） */
    val gainNowDb: Float? = null,
)

private val Amber = Color(0xFFE0B040)

/**
 * 音声の画面（MENU → 音声、または撮影画面のメーターを押す）。
 * 左：指向性のパッド（横 = 広がり、縦 = 前の絞り）。録画中も動かせる。
 * 中：入力・シーン・整える（風・雑音・低域・声）・音量（スライダー）・詳細（たたむ）。
 * 右：閉じると状態。録画中は、音源や記録の形を変える行だけ触れない。
 */
@Composable
fun AudioScreen(
    ui: AudioUi,
    version: String,
    onParams: (AudioParams) -> Unit,
    onScene: (AudioScene) -> Unit,
    onMic: (Int) -> Unit,
    onUsbRole: (Int) -> Unit,
    onTest: () -> Unit,
    onClose: () -> Unit,
) {
    val p = ui.params
    val on = ui.micIndex != 0
    val app = on && p.processing == AudioProcessing.APP
    val live = !ui.recording          // 録画中は変えられない行
    Row(
        Modifier.fillMaxSize().background(Color(0xF2101010))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        // ---- 指向性のパッド
        Column(Modifier.weight(1.05f).fillMaxHeight().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("指向性", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(String.format(Locale.US, "広がり %d%%・絞り %d%%", p.width, p.focus), color = Quiet, fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                ui.meter?.let { Box(Modifier.width(96.dp)) { StereoMeter(it) } }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val side = if (maxWidth < maxHeight) maxWidth else maxHeight
                DirectivityPad(p, ui.zoom01, ui.meter, enabled = app, modifier = Modifier.size(side)) { w, f -> onParams(p.copy(width = w, focus = f)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                StereoMode.entries.forEach { m ->
                    Key(m.label, p.stereo == m, app && (live || !p.msRaw), Modifier.weight(1f)) { onParams(p.copy(stereo = m)) }
                }
                Key("ズーム連動", p.zoomLink, app, Modifier.weight(1.6f)) { onParams(p.copy(zoomLink = !p.zoomLink)) }
                Key("MS のまま", p.msRaw && p.stereo == StereoMode.MS, app && live && p.stereo == StereoMode.MS, Modifier.weight(1.6f)) {
                    onParams(p.copy(msRaw = !p.msRaw))
                }
                Key("戻す", false, app, Modifier.weight(1f)) { onParams(p.copy(width = 100, focus = 0)) }
            }
            Text(
                if (p.stereo == StereoMode.MS) "MS：M（前）に絞りを掛け、S（横向きの 8 の字）の量で広がりを決める。" +
                    (if (p.msRaw) "左＝M・右＝S のまま記録（編集で広がりを決める）" else "その場で左右に戻して記録")
                else "AB：2 本の時間差で広がる自然なステレオ。絞りは両方に掛ける",
                color = Quiet, fontSize = 11.sp, lineHeight = 13.sp,
            )
            Text("内蔵の 2 本は前と後ろを区別できないため、図の形は後ろにも同じだけ向く", color = Color(0xFF777777), fontSize = 10.sp, lineHeight = 12.sp)
        }

        // ---- 設定
        var more by remember { mutableStateOf(false) }
        Column(
            Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(start = 4.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Section("入力")
            Seg("録音", listOf("なし", "自動", "内蔵", "外部"), ui.micIndex, live) { onMic(it) }
            Seg("音処理", AudioProcessing.entries.map { it.label }, p.processing.ordinal, on && live) { onParams(p.copy(processing = AudioProcessing.entries[it])) }
            if (ui.usbRole != null) Seg("USB機器", listOf("マイク", "聞く用"), ui.usbRole, on && live) { onUsbRole(it) }

            Section("シーン" + if (p.scene == AudioScene.CUSTOM) "（カスタム）" else "")
            Seg("", AudioScene.entries.filter { it != AudioScene.CUSTOM }.map { it.label },
                AudioScene.entries.filter { it != AudioScene.CUSTOM }.indexOf(p.scene), app) { onScene(AudioScene.entries[it]) }

            Section("整える")
            Seg("風", WindMode.entries.map { it.label }, p.wind.ordinal, app) { onParams(p.copy(wind = WindMode.entries[it])) }
            Seg("雑音", NoiseMode.entries.map { it.label }, p.noise.ordinal, app) { onParams(p.copy(noise = NoiseMode.entries[it])) }
            Seg("低域", AudioParams.LOW_CUTS.map { if (it == 0) "切" else "$it" }, AudioParams.LOW_CUTS.indexOf(p.lowCutHz).coerceAtLeast(0), app) {
                onParams(p.copy(lowCutHz = AudioParams.LOW_CUTS[it]))
            }
            Seg("声", listOf("切", "聞きやすく"), if (p.voice) 1 else 0, app) { onParams(p.copy(voice = it == 1)) }

            Section("音量")
            Seg("", com.myfilmcamera.audio.dsp.GainMode.entries.map { it.label }, p.gainMode.ordinal, app) {
                onParams(p.copy(gainMode = com.myfilmcamera.audio.dsp.GainMode.entries[it]))
            }
            val auto = p.gainMode == com.myfilmcamera.audio.dsp.GainMode.AUTO
            GainSlider(if (auto) (ui.gainNowDb ?: p.gainDb.toFloat()).roundToInt().coerceIn(AudioParams.GAIN_MIN, AudioParams.GAIN_MAX) else p.gainDb,
                enabled = app && !auto) { onParams(p.copy(gainDb = it)) }
            Text(
                if (auto) "自動：約 10 秒の大きさを −20 dBFS に。小さい音は足りない分の半分だけ上げて遠近を残す。山は −3 dBFS、静かな所の雑音は −60 dBFS を超えない所まで（つまみは今の音量）"
                else "固定：この音量のまま。大きな音はリミッターで −1 dBFS に抑える",
                color = Quiet, fontSize = 11.sp, lineHeight = 13.sp,
            )

            Section("イヤホンで聞く")
            Seg("聞く音", MonitorMode.entries.map { it.label }, p.monitor.ordinal, on) { onParams(p.copy(monitor = MonitorMode.entries[it])) }
            Seg("音量", AudioParams.MONITOR_DBS.map { if (it > 0) "+$it" else if (it < 0) "−${-it}" else "0" },
                AudioParams.MONITOR_DBS.indexOf(p.monitorDb).coerceAtLeast(0), on && p.monitor != MonitorMode.OFF) {
                onParams(p.copy(monitorDb = AudioParams.MONITOR_DBS[it]))
            }
            Text(
                when {
                    p.monitor == MonitorMode.OFF -> "録画中もいつでも入れられる。" + (ui.headphones?.let { "（$it）" } ?: "イヤホンをつなぐと聞ける")
                    ui.headphones == null -> "イヤホンがつながっていません（スピーカーには鳴らさない）"
                    !ui.monitorOn -> "${ui.headphones}：${ui.monitorState}"
                    else -> "${ui.headphones}：約 ${ui.monitorLatencyMs} ms 遅れ。" +
                        (if (p.monitor == MonitorMode.DIRECT) "マイクの音をすぐ返す（処理は掛からない）" else "録る音そのもの（風・雑音・指向性・音量の効きを確かめられる）")
                },
                color = Quiet, fontSize = 11.sp, lineHeight = 13.sp,
            )

            Row(Modifier.fillMaxWidth().clickable { more = !more }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (more) "詳細 ▲" else "詳細 ▼", color = Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            if (more) {
                Seg("操作音", listOf("抑える", "切"), if (p.clickSuppress) 0 else 1, app && live) { onParams(p.copy(clickSuppress = it == 0)) }
                Seg("縦位置", listOf("モノラル", "上下のまま"), if (p.portraitMono) 0 else 1, app && live) { onParams(p.copy(portraitMono = it == 0)) }
                Seg("左右", listOf("自動", "反転"), if (p.swapLR) 1 else 0, on && live) { onParams(p.copy(swapLR = it == 1)) }
                Seg("処理前も保存", listOf("入", "切"), if (p.keepRaw) 0 else 1, app && live) { onParams(p.copy(keepRaw = it == 0)) }
                Seg("待機メーター", listOf("入", "切"), if (p.standbyMeter) 0 else 1, on) { onParams(p.copy(standbyMeter = it == 0)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("音のテスト", color = Quiet, fontSize = 12.sp, modifier = Modifier.width(76.dp))
                    Key(if (ui.testing) "実行中" else "実行して送る", false, live && !ui.testing, Modifier.weight(1f)) { onTest() }
                }
            }
        }

        // ---- 閉じる・状態
        Column(
            Modifier.width(150.dp).fillMaxHeight().background(Body).verticalScroll(rememberScrollState()).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF2A2A2A))
                        .border(1.dp, Color(0xFF555555), RoundedCornerShape(10.dp)).clickable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) { Pictogram(Picto.CLOSE, Ink, 24.dp) }
            }
            if (ui.recording) Text("録画中：音源・記録の形の行は止めてから変えられます", color = Color(0xFFE5483B), fontSize = 11.sp, lineHeight = 13.sp)
            ui.status.forEach { (k, v) ->
                Column {
                    Text(k, color = Quiet, fontSize = 11.sp, lineHeight = 13.sp)
                    Text(v, color = Ink, fontSize = 12.sp, lineHeight = 15.sp)
                }
            }
            Text("v$version", color = Quiet, fontSize = 11.sp)
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
}

/** 名前と、同じ幅に並べた選択肢（押すと選ぶ） */
@Composable
private fun Seg(label: String, options: List<String>, selected: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (label.isNotEmpty()) Text(label, color = if (enabled) Quiet else Disabled, fontSize = 12.sp, maxLines = 1, modifier = Modifier.width(76.dp))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            options.forEachIndexed { i, o -> Key(o, i == selected, enabled, Modifier.weight(1f)) { onSelect(i) } }
        }
    }
}

@Composable
private fun Key(label: String, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.height(34.dp).keyFrame(selected, enabled, 6.dp, onClick), contentAlignment = Alignment.Center) {
        Text(label, color = if (enabled) Ink else Disabled, fontSize = if (label.length >= 5) 11.sp else 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, maxLines = 1)
    }
}

/** 固定の音量 GAIN_MIN〜GAIN_MAX（1 dB 刻み）。押したまま左右に動かす。自動のときは今の音量を出す（触れない） */
@Composable
private fun GainSlider(db: Int, enabled: Boolean, onChange: (Int) -> Unit) {
    val cb by rememberUpdatedState(onChange)
    val span = AudioParams.GAIN_MAX - AudioParams.GAIN_MIN
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(String.format(Locale.US, "%+d dB", db), color = if (enabled) Ink else Disabled, fontSize = 13.sp, modifier = Modifier.width(76.dp))
        Canvas(
            Modifier.weight(1f).height(34.dp).pointerInput(enabled) {
                if (!enabled) return@pointerInput
                trackPress { pos, _ ->
                    val v = (AudioParams.GAIN_MIN + pos.x / size.width * span).roundToInt().coerceIn(AudioParams.GAIN_MIN, AudioParams.GAIN_MAX)
                    cb(if (abs(v) <= 1) 0 else v)
                }
            },
        ) {
            val y = size.height / 2
            drawLine(Color(0xFF3A3A3A), Offset(0f, y), Offset(size.width, y), strokeWidth = 6f)
            val x0 = (-AudioParams.GAIN_MIN).toFloat() / span * size.width
            drawLine(Color(0xFF666666), Offset(x0, y - 10f), Offset(x0, y + 10f), strokeWidth = 2f)   // 0 dB
            val x = (db - AudioParams.GAIN_MIN).toFloat() / span * size.width
            drawLine(if (enabled) Accent else Disabled, Offset(x0, y), Offset(x, y), strokeWidth = 6f)
            drawCircle(if (enabled) Accent else Disabled, 11f, Offset(x, y))
        }
    }
}

/**
 * 指向性のパッド：横 = 広がり（左端 0% = モノラル、中央 100% = そのまま、右端 200% = 広い）、
 * 縦 = 前の絞り（下 0% = 全方向、上 100% = 横と周りの音を強く抑える）。押したまま動かすレバー。
 * 後ろには、いまの値での左右のチャンネルの拾い方を上から見た形で描く（青 = L、黄 = R）。
 * 中央の線（100%）と下端（0%）の近くでは吸い付く。
 */
@Composable
private fun DirectivityPad(p: AudioParams, zoom01: Float, meter: AudioMeterUi?, enabled: Boolean, modifier: Modifier, onChange: (Int, Int) -> Unit) {
    val cb by rememberUpdatedState(onChange)
    Box(modifier) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(enabled) {
                if (!enabled) return@pointerInput
                trackPress { pos, _ ->
                    var w = (pos.x / size.width * 200f).roundToInt().coerceIn(0, 200)
                    if (abs(w - 100) <= 6) w = 100
                    if (w <= 4) w = 0
                    var f = ((1f - pos.y / size.height) * 100f).roundToInt().coerceIn(0, 100)
                    if (f <= 4) f = 0
                    if (f >= 96) f = 100
                    cb(w, f)
                }
            },
        ) {
            val s = size.minDimension
            drawRoundRect(Color(0xFF1C1C1C), cornerRadius = CornerRadius(14f))
            drawRoundRect(if (enabled) Color(0xFF3A3A3A) else Color(0xFF2A2A2A), cornerRadius = CornerRadius(14f), style = Stroke(2f))
            // 目盛り：広がり 50・100・150%、絞り 50%
            val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
            for (q in listOf(0.25f, 0.75f)) drawLine(Color(0xFF2C2C2C), Offset(size.width * q, 0f), Offset(size.width * q, size.height), 1f)
            drawLine(Color(0xFF444444), Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), 2f, pathEffect = dash)
            drawLine(Color(0xFF2C2C2C), Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1f)

            // 左右それぞれのチャンネルの拾い方（上から見た形、上 = 前、右 = 右）。
            // 広がりを上げると 2 つが左右に割れて重心が外へ動き、0% では 1 つの円に重なる。
            // 絞りを上げると横がへこみ、前に寄る。内蔵の 2 本は前後を区別できないので、後ろ半分は薄く描く
            val focus = p.effectiveFocus(zoom01); val width = p.effectiveWidth(zoom01)
            val lat = AudioParams.lateralDepth(focus)
            val c = Offset(size.width / 2, size.height / 2)
            val r0 = s * 0.36f
            val ms = p.stereo == StereoMode.MS
            fun g(th: Double): Float {   // 絞り：横から来る音ほど下がる（図はなめらかな sin² で描く）
                val sn = sin(th).toFloat()
                return 1f - lat * sn * sn
            }
            // 左チャンネル（side = −1）・右チャンネル（+1）の大きさ。MS：(M ∓ w·S)/2、AB：時間差の定位を大きさに置き換えた目安
            fun lobe(side: Int, th: Double): Float {
                val sn = sin(th).toFloat()
                return if (ms) abs(g(th) + side * width * sn) / 2f
                else g(th) * (1f + side * 0.45f * width.coerceAtMost(2f) * sn) / 2f
            }
            var mx = 1e-6f
            for (i in 0..72) { val th = 2 * PI * i / 72; mx = maxOf(mx, lobe(-1, th), lobe(1, th)) }
            fun pt(side: Int, th: Double): Offset {
                val r = r0 * lobe(side, th) / mx
                return Offset(c.x + (r * sin(th)).toFloat(), c.y - (r * cos(th)).toFloat())
            }
            val alphaOn = if (enabled) 1f else 0.35f
            for ((side, col) in listOf(-1 to Accent, 1 to Amber)) {
                val full = Path(); val front = Path()
                for (i in 0..96) {
                    val th = 2 * PI * i / 96 - PI   // 真後ろから一周
                    val q = pt(side, th)
                    if (i == 0) full.moveTo(q.x, q.y) else full.lineTo(q.x, q.y)
                }
                full.close()
                for (i in 0..48) {
                    val th = PI * i / 48 - PI / 2   // 左（−90°）から前を通って右（+90°）
                    val q = pt(side, th)
                    if (i == 0) front.moveTo(q.x, q.y) else front.lineTo(q.x, q.y)
                }
                drawPath(full, col.copy(alpha = 0.10f * alphaOn))
                drawPath(full, col.copy(alpha = 0.25f * alphaOn), style = Stroke(1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))))
                drawPath(front, col.copy(alpha = 0.95f * alphaOn), style = Stroke(3f))
                // チャンネルの重心（前半分の形の重心）
                var sx = 0f; var sy = 0f; var sw = 0f
                for (i in 0..48) {
                    val th = PI * i / 48 - PI / 2
                    val w2 = lobe(side, th) / mx
                    val q = pt(side, th)
                    sx += (q.x - c.x) * w2; sy += (q.y - c.y) * w2; sw += w2
                }
                if (sw > 0f) drawCircle(col.copy(alpha = alphaOn), 6f, Offset(c.x + sx / sw, c.y + sy / sw))
            }

            // いまの音の重心：左右の偏りの向きに点、左右の似かたが低いほど広い弧（実際に録れている音）
            if (meter != null && enabled && meter.rmsDb > -70f) {
                val ang = kotlin.math.asin(meter.pan.coerceIn(-1f, 1f).toDouble())       // 0 = 正面、± = 左右
                val spread = Math.toDegrees(kotlin.math.acos(meter.corr.coerceIn(-1f, 1f).toDouble())).toFloat().coerceIn(6f, 90f)
                val rr = r0 * 1.12f
                val box = androidx.compose.ui.geometry.Rect(c.x - rr, c.y - rr, c.x + rr, c.y + rr)
                val startDeg = (Math.toDegrees(ang).toFloat() - 90f) - spread
                drawArc(Color.White.copy(alpha = 0.35f), startDeg, spread * 2, useCenter = false,
                    topLeft = box.topLeft, size = box.size, style = Stroke(10f))
                val loud = ((meter.rmsDb + 60f) / 60f).coerceIn(0.15f, 1f)
                drawCircle(Color.White, 5f + 9f * loud, Offset(c.x + (rr * sin(ang)).toFloat(), c.y - (rr * cos(ang)).toFloat()))
            }

            // 端末（上から見た横向き）と前の向き
            drawRect(Color(0xFF888888), Offset(c.x - s * 0.08f, c.y - s * 0.012f), Size(s * 0.16f, s * 0.024f))
            drawLine(Color(0xFF888888), Offset(c.x, c.y - s * 0.02f), Offset(c.x, c.y - s * 0.07f), 2f)

            // つまみ（ズーム連動なら、いま効いている位置を輪で）
            val kx = p.width / 200f * size.width; val ky = (1f - p.focus / 100f) * size.height
            if (p.zoomLink && zoom01 > 0.01f) {
                drawCircle(Accent.copy(alpha = 0.5f), 12f, Offset(width / 2f * size.width, (1f - focus) * size.height), style = Stroke(2f))
            }
            drawCircle(Color(0x66000000), 20f, Offset(kx, ky))
            drawCircle(if (enabled) Accent else Disabled, 15f, Offset(kx, ky))
            drawCircle(Color.White, 5f, Offset(kx, ky))
        }
        val lc = if (enabled) Quiet else Disabled
        Text("鋭い", color = lc, fontSize = 11.sp, modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp))
        Text("全方向", color = lc, fontSize = 11.sp, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp))
        Text("モノ", color = lc, fontSize = 11.sp, modifier = Modifier.align(Alignment.CenterStart).padding(start = 6.dp))
        Text("広い", color = lc, fontSize = 11.sp, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp))
        Text("前 ↑", color = lc, fontSize = 10.sp, modifier = Modifier.align(Alignment.TopStart).padding(6.dp))
        Text("L 青・R 黄　○ いまの音", color = lc, fontSize = 10.sp, modifier = Modifier.align(Alignment.BottomStart).padding(6.dp))
    }
}
