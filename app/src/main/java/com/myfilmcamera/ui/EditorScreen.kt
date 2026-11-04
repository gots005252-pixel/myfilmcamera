package com.myfilmcamera.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.myfilmcamera.editor.EditExporter
import com.myfilmcamera.editor.EditSource
import com.myfilmcamera.editor.EditState
import com.myfilmcamera.editor.Title
import com.myfilmcamera.editor.TitlePos
import com.myfilmcamera.editor.TitleSize
import com.myfilmcamera.gallery.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private enum class Panel(val label: String) { CUT("切り貼り"), TC("TC"), MULTI("マルチカム"), TITLE("テロップ") }

private val CamColors = listOf(Color(0xFF4F86C6), Color(0xFFD08A3C), Color(0xFF5BAA6B), Color(0xFFB45FA8), Color(0xFFC9C04A), Color(0xFF6CB8B8))

/**
 * 動画の編集：切り貼り・テロップ・タイムコードでの位置合わせとマルチカム。
 * 元の動画は残し、新しい動画として書き出す。
 */
@Composable
fun EditorScreen(items: List<MediaItem>, onClose: () -> Unit, onExported: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sources by produceState<List<EditSource>?>(null, items) {
        value = withContext(Dispatchers.IO) { runCatching { EditExporter.load(context, items) }.getOrDefault(emptyList()) }
    }
    val srcs = sources
    if (srcs == null || srcs.isEmpty()) {
        Box(Modifier.fillMaxSize().background(Color(0xFF0C0C0C)), contentAlignment = Alignment.Center) {
            Text(if (srcs == null) "読み込み中…" else "動画を読めません", color = Quiet)
        }
        BackHandler { onClose() }
        return
    }
    var edit by remember(srcs) { mutableStateOf(EditState.of(srcs)) }
    var playhead by remember { mutableLongStateOf(0L) }
    var selected by remember { mutableIntStateOf(0) }
    var panel by remember { mutableStateOf(Panel.CUT) }
    var note by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf<String?>(null) }
    var cancel by remember { mutableStateOf(false) }
    /** 書き出しに失敗したときの詳しい記録（送れるように残す） */
    var errorLog by remember { mutableStateOf<String?>(null) }
    var lastStage by remember { mutableStateOf("") }
    val player = remember { EditPlayer(context) }
    DisposableEffect(Unit) { onDispose { player.release() } }
    LaunchedEffect(note) { if (note != null) { delay(3000); note = null } }

    fun setEdit(e: EditState) {
        edit = e
        selected = selected.coerceIn(0, (e.segments.size - 1).coerceAtLeast(0))
        playhead = playhead.coerceIn(0L, e.totalUs)
        player.show(e, playhead)
    }
    fun seek(t: Long) { playhead = t.coerceIn(0L, edit.totalUs); player.pause(); player.show(edit, playhead) }
    val frameUs = 1_000_000L / (srcs.firstOrNull()?.fps ?: 30).coerceAtLeast(1)

    BackHandler { if (exporting == null) onClose() }
    // 再生中は、プレーヤーの位置からできあがりの時刻を追う
    LaunchedEffect(Unit) {
        while (true) {
            if (player.playing) player.position(edit)?.let { playhead = it }
            delay(40)
        }
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF0C0C0C)).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}) {
        // プレビュー・タイムライン
        val previewPane: @Composable (Modifier) -> Unit = { m ->
            Column(m.padding(6.dp)) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val (src, _) = edit.sourceAt(playhead)
                    val s = srcs[src]
                    val ratio = if (s.rotation % 180 != 0) s.height.toFloat() / s.width else s.width.toFloat() / s.height.coerceAtLeast(1)
                    Box(Modifier.aspectRatio(ratio.coerceIn(0.3f, 3f), matchHeightConstraintsFirst = true)) {
                        AndroidView(factory = { ctx -> player.view(ctx) { player.show(edit, playhead) } }, modifier = Modifier.fillMaxSize())
                        // テロップは表示だけ重ねる（書き出しでは同じ位置に焼き込む）
                        for (t in edit.titleAt(playhead)) {
                            Text(
                                t.text, color = Color.White, fontSize = (t.size.ratio * 260).sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                                modifier = Modifier.align(when (t.pos) { TitlePos.TOP -> Alignment.TopCenter; TitlePos.MIDDLE -> Alignment.Center; TitlePos.BOTTOM -> Alignment.BottomCenter })
                                    .padding(vertical = 12.dp, horizontal = 16.dp).background(Color(0x55000000), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp),
                            )
                        }
                    }
                }
                // 時刻とタイムコード
                val tc = edit.tcFramesAt(playhead)
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(time(playhead) + " / " + time(edit.totalUs), color = Ink, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                    Spacer(Modifier.weight(1f))
                    Text(
                        (tc?.let { "TC " + EditState.tcText(it.first, it.second) } ?: "TCなし") + "  " + srcs[edit.sourceAt(playhead).first].label,
                        color = Accent, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
                    )
                }
                Slider(
                    value = playhead.toFloat(), valueRange = 0f..edit.totalUs.coerceAtLeast(1L).toFloat(),
                    onValueChange = { seek(it.toLong()) }, modifier = Modifier.fillMaxWidth().height(28.dp),
                )
                // 片の並び（長さに比例、色はカメラ）
                Row(Modifier.fillMaxWidth().height(34.dp).padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    edit.segments.forEachIndexed { i, sg ->
                        Box(
                            Modifier.weight(sg.lenUs.coerceAtLeast(1L).toFloat()).fillMaxHeight().clip(RoundedCornerShape(3.dp))
                                .background(CamColors[sg.src % CamColors.size].copy(alpha = if (i == selected) 1f else 0.55f))
                                .border(if (i == selected) 2.dp else 0.dp, Color.White, RoundedCornerShape(3.dp))
                                .clickable { selected = i; seek(edit.segStartUs(i)) },
                            contentAlignment = Alignment.Center,
                        ) { Text(srcs[sg.src].label, color = Color.White, fontSize = 11.sp, maxLines = 1) }
                    }
                }
                // テロップの位置
                if (edit.titles.isNotEmpty()) {
                    Box(Modifier.fillMaxWidth().height(8.dp).padding(horizontal = 6.dp)) {
                        val total = edit.totalUs.coerceAtLeast(1L).toFloat()
                        Row(Modifier.fillMaxSize()) {
                            var last = 0L
                            for (t in edit.titles.sortedBy { it.startUs }) {
                                val gap = (t.startUs - last).coerceAtLeast(0L)
                                if (gap > 0) Spacer(Modifier.weight(gap / total))
                                Box(Modifier.weight(((t.endUs - maxOf(t.startUs, last)).coerceAtLeast(1L)) / total).fillMaxHeight().background(Color(0xFFE8E0B0)))
                                last = maxOf(last, t.endUs)
                            }
                            if (last < edit.totalUs) Spacer(Modifier.weight((edit.totalUs - last) / total))
                        }
                    }
                }
            }
        }
        // 操作
        val controlsPane: @Composable (Modifier) -> Unit = { m ->
            Column(
                m.background(Body).verticalScroll(rememberScrollState()).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.weight(1f)) { EdButton("閉じる", enabled = exporting == null, onClick = onClose) }
                    Box(Modifier.weight(1f)) {
                        EdButton(if (player.playing) "停止" else "再生", active = player.playing) {
                            if (player.playing) player.pause() else player.play(edit, playhead)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.weight(1f)) { EdButton("◀ 1コマ") { seek(playhead - frameUs) } }
                    Box(Modifier.weight(1f)) { EdButton("1コマ ▶") { seek(playhead + frameUs) } }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Panel.entries.forEach { p ->
                        Box(Modifier.weight(1f)) { EdButton(p.label, small = true, active = panel == p) { panel = p } }
                    }
                }
                when (panel) {
                    Panel.CUT -> CutPanel(edit, selected, playhead, onEdit = ::setEdit, onSelect = { selected = it })
                    Panel.TC -> TcPanel(edit, selected, onEdit = ::setEdit, onSeek = ::seek, onNote = { note = it })
                    Panel.MULTI -> MultiPanel(srcs, edit, playhead, onEdit = { setEdit(it) }, onNote = { note = it })
                    Panel.TITLE -> TitlePanel(edit, playhead, onEdit = ::setEdit)
                }
                Spacer(Modifier.height(4.dp))
                EdButton(exporting ?: "書き出す", active = exporting == null, enabled = exporting == null) {
                    player.pause()
                    cancel = false
                    exporting = "準備中…"
                    scope.launch {
                        val r = withContext(Dispatchers.IO) {
                            runCatching {
                                EditExporter.export(context, edit, { what, f -> lastStage = what; exporting = "$what ${(f * 100).toInt()}%" }, { cancel })
                            }
                        }
                        exporting = null
                        r.onSuccess { errorLog = null; onExported("書き出しました（元の動画は残っています）") }
                            .onFailure { t ->
                                note = "書き出せません：${t.message ?: t.javaClass.simpleName}"
                                errorLog = buildString {
                                    append("MyFilmCamera 書き出しのエラー\n")
                                    append(android.os.Build.MODEL).append(" Android ").append(android.os.Build.VERSION.RELEASE).append("\n")
                                    append("段階：").append(lastStage).append("\n")
                                    srcs.forEach { append("素材 ${it.label}: ${it.name} ${it.width}x${it.height} rot${it.rotation} ${it.fps}fps ${it.durationUs / 1000}ms tc=${it.tcStartFrames} lpcm=${it.lpcm} audio=${it.hasAudio}\n") }
                                    edit.segments.forEach { append("片 ${srcs[it.src].label} ${it.inUs}〜${it.outUs}\n") }
                                    append("テロップ ${edit.titles.size}件・音声 ${edit.audioMaster}\n\n")
                                    append(android.util.Log.getStackTraceString(t))
                                }
                            }
                    }
                }
                if (exporting != null) EdButton("中止", danger = true) { cancel = true }
                Text(
                    "コマ単位で書き出します（再圧縮）。タイムコードは先頭の片の元のタイムコードを引き継ぎます。" +
                        (if (srcs[edit.segments.firstOrNull()?.src ?: 0].mov) "MOV：音声は無圧縮" else "MP4：音声は AAC"),
                    color = Quiet, fontSize = 11.sp,
                )
                errorLog?.let { log ->
                    EdButton("エラーの記録を送る", danger = true) { Share.text(context, log, title = "MyFilmCamera 書き出しのエラー", subject = "MyFilmCamera 書き出しのエラー") }
                }
            }
        }
        // 縦持ちは上下（プレビュー・操作）、横持ちは左右に並べる
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxHeight > maxWidth) Column(Modifier.fillMaxSize()) {
                previewPane(Modifier.weight(0.48f).fillMaxWidth())
                controlsPane(Modifier.weight(0.52f).fillMaxWidth())
            } else Row(Modifier.fillMaxSize()) {
                previewPane(Modifier.weight(1f).fillMaxHeight())
                controlsPane(Modifier.width(236.dp).fillMaxHeight())
            }
        }
        note?.let { Note(it, Modifier.align(Alignment.TopCenter)) }
    }
}

// ============================================================ 操作の欄

@Composable
private fun CutPanel(edit: EditState, selected: Int, playhead: Long, onEdit: (EditState) -> Unit, onSelect: (Int) -> Unit) {
    EdButton("ここで分割") {
        val e = edit.split(playhead)
        onEdit(e)
        onSelect(e.locate(playhead).first)
    }
    val seg = edit.segments.getOrNull(selected)
    Label2("選んだ片：${selected + 1}/${edit.segments.size}" + (seg?.let { "・${time(it.lenUs)}" } ?: ""))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.weight(1f)) { EdButton("← 前へ", enabled = selected > 0) { onEdit(edit.move(selected, -1)); onSelect(selected - 1) } }
        Box(Modifier.weight(1f)) { EdButton("後ろへ →", enabled = selected < edit.segments.size - 1) { onEdit(edit.move(selected, 1)); onSelect(selected + 1) } }
    }
    // 再生位置が選んだ片の中にあれば、そこを始まり・終わりにする
    val (pi, off) = edit.locate(playhead)
    val inside = pi == selected && seg != null
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.weight(1f)) { EdButton("ここから", enabled = inside) { seg?.let { onEdit(edit.trim(selected, inUs = it.inUs + off)) } } }
        Box(Modifier.weight(1f)) { EdButton("ここまで", enabled = inside) { seg?.let { onEdit(edit.trim(selected, outUs = it.inUs + off)) } } }
    }
    EdButton("選んだ片を削除", danger = true, enabled = edit.segments.size > 1) { onEdit(edit.delete(selected)) }
    Label2("片をタップで選び、再生位置（スライダー・コマ送り）で切ります")
}

@Composable
private fun TcPanel(edit: EditState, selected: Int, onEdit: (EditState) -> Unit, onSeek: (Long) -> Unit, onNote: (String) -> Unit) {
    val seg = edit.segments.getOrNull(selected)
    val src = seg?.let { edit.sources[it.src] }
    val fps = src?.tcFps ?: 30
    var text by remember { mutableStateOf("") }
    if (src?.tcStartFrames == null) Label2("選んだ片の素材にはタイムコードがありません")
    seg?.let { s ->
        edit.segTcUs(selected)?.let { (a, b) ->
            Label2("選んだ片：IN ${EditState.tcText(a * fps / 1_000_000L, fps)}\nOUT ${EditState.tcText(b * fps / 1_000_000L, fps)}")
        }
    }
    OutlinedTextField(
        value = text, onValueChange = { text = it.take(11) }, singleLine = true,
        label = { Text("TC（時:分:秒:コマ）", fontSize = 11.sp) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
    fun parsed(): Long? = EditState.parseTc(text, fps).also { if (it == null) onNote("TC を読めません（例 12:34:56:10）") }
    EdButton("この TC へ移動") {
        parsed()?.let { tc -> edit.timeOfTc(tc)?.let(onSeek) ?: onNote("その TC は編集の中にありません") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.weight(1f)) { EdButton("IN を TC で", enabled = src?.tcStartFrames != null) { parsed()?.let { onEdit(edit.trimByTc(selected, inTcUs = it)) } } }
        Box(Modifier.weight(1f)) { EdButton("OUT を TC で", enabled = src?.tcStartFrames != null) { parsed()?.let { onEdit(edit.trimByTc(selected, outTcUs = it)) } } }
    }
    Label2("IN・OUT は選んだ片の始まり・終わり（素材の範囲内）。数字だけでも入力できます（例 12345610）")
}

@Composable
private fun MultiPanel(srcs: List<EditSource>, edit: EditState, playhead: Long, onEdit: (EditState) -> Unit, onNote: (String) -> Unit) {
    val withTc = srcs.count { it.tcStartFrames != null }
    Label2("タイムコード付きの素材 $withTc 本（BT同期・時刻同期で撮ったもの）")
    EdButton("TC で同期して並べる", enabled = withTc >= 2) {
        EditState.multicam(srcs)?.let { onEdit(it); onNote("全員が撮っていた範囲で並べました（映像・音声とも ${srcs[it.segments[0].src].label}）") }
            ?: onNote("同じ時間に撮った部分がありません")
    }
    Label2("再生位置から次の切れ目まで、映像を切り替え")
    srcs.indices.filter { srcs[it].tcStartFrames != null }.chunked(3).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            row.forEach { i ->
                Box(Modifier.weight(1f)) {
                    EdButton("${srcs[i].label} に", active = edit.sourceAt(playhead).first == i) {
                        val e = edit.switchCamera(playhead, i)
                        if (e === edit) onNote("${srcs[i].label} はこの位置を撮っていません") else onEdit(e)
                    }
                }
            }
            repeat(3 - row.size) { Box(Modifier.weight(1f)) {} }
        }
    }
    Label2("音声（映像を切り替えても途切れない）")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.weight(1f)) { EdButton("各片", small = true, active = edit.audioMaster == null) { onEdit(edit.copy(audioMaster = null)) } }
        srcs.indices.filter { srcs[it].tcStartFrames != null && srcs[it].hasAudio }.take(4).forEach { i ->
            Box(Modifier.weight(1f)) { EdButton(srcs[i].label, small = true, active = edit.audioMaster == i) { onEdit(edit.copy(audioMaster = i)) } }
        }
    }
    // 録画時の音処理の前・後（処理前の音は v0.47.0 以降の動画の副トラック）
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.weight(1f)) { EdButton("処理後の音", small = true, active = !edit.rawAudio) { onEdit(edit.copy(rawAudio = false)) } }
        Box(Modifier.weight(1f)) { EdButton("処理前の音", small = true, active = edit.rawAudio) { onEdit(edit.copy(rawAudio = true)) } }
    }
    // MS のまま録った素材があれば、LR に戻すときの広がり（S の量）を選ぶ
    if (srcs.any { it.ms } && !edit.rawAudio) {
        Label2("MS の広がり（S の量）")
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(0, 50, 100, 150, 200).forEach { w ->
                Box(Modifier.weight(1f)) { EdButton("$w%", small = true, active = edit.msWidth == w) { onEdit(edit.copy(msWidth = w)) } }
            }
        }
    }
}

@Composable
private fun TitlePanel(edit: EditState, playhead: Long, onEdit: (EditState) -> Unit) {
    var text by remember { mutableStateOf("") }
    var pos by remember { mutableStateOf(TitlePos.BOTTOM) }
    var size by remember { mutableStateOf(TitleSize.M) }
    OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("テロップの文字", fontSize = 11.sp) }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TitlePos.entries.forEach { p -> Box(Modifier.weight(1f)) { EdButton(p.label, small = true, active = pos == p) { pos = p } } }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TitleSize.entries.forEach { s -> Box(Modifier.weight(1f)) { EdButton(s.label, small = true, active = size == s) { size = s } } }
    }
    EdButton("ここから3秒 追加", enabled = text.isNotBlank()) {
        val end = minOf(edit.totalUs, playhead + 3_000_000L)
        if (end - playhead >= EditState.MIN_US) {
            onEdit(edit.copy(titles = edit.titles + Title(System.nanoTime(), text.trim(), playhead, end, pos, size)))
            text = ""
        }
    }
    val here = edit.titleAt(playhead)
    if (here.isEmpty()) Label2("この位置のテロップはありません")
    for (t in here) {
        Column(Modifier.fillMaxWidth().border(1.dp, Color(0xFF3E3E3E), RoundedCornerShape(6.dp)).padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(t.text, color = Ink, fontSize = 13.sp, maxLines = 2)
            Text("${time(t.startUs)}〜${time(t.endUs)}・${t.pos.label}・${t.size.label}", color = Quiet, fontSize = 11.sp)
            fun upd(n: Title) = onEdit(edit.copy(titles = edit.titles.map { if (it.id == t.id) n else it }))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.weight(1f)) { EdButton("ここから", small = true, enabled = playhead < t.endUs - EditState.MIN_US) { upd(t.copy(startUs = playhead)) } }
                Box(Modifier.weight(1f)) { EdButton("ここまで", small = true, enabled = playhead > t.startUs + EditState.MIN_US) { upd(t.copy(endUs = playhead)) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.weight(1f)) { EdButton("文字を差替", small = true, enabled = text.isNotBlank()) { upd(t.copy(text = text.trim(), pos = pos, size = size)); text = "" } }
                Box(Modifier.weight(1f)) { EdButton("削除", small = true, danger = true) { onEdit(edit.copy(titles = edit.titles.filter { it.id != t.id })) } }
            }
        }
    }
    Label2("テロップは書き出すときに映像へ焼き込みます。表示の終わりは「ここまで」で再生位置に合わせます")
}

// ============================================================ 部品

@Composable
private fun EdButton(label: String, enabled: Boolean = true, active: Boolean = false, danger: Boolean = false, small: Boolean = false, onClick: () -> Unit) =
    PanelButton(label, enabled, active, danger, height = if (small) 34.dp else 40.dp, fontSize = if (small) 12.sp else 14.sp,
        corner = 7.dp, maxLines = 1, onClick = onClick)

@Composable
private fun Label2(text: String) = Text(text, color = Quiet, fontSize = 11.sp, modifier = Modifier.fillMaxWidth())

private fun time(us: Long): String {
    val ms = us / 1000
    val s = ms / 1000
    return String.format(Locale.US, "%d:%02d.%02d", s / 60, s % 60, (ms % 1000) / 10)
}

// ============================================================ プレビュー

/**
 * 編集のプレビュー：いまの片の素材を MediaPlayer で映す。片の終わりで次の片へ移る
 */
private class EditPlayer(private val context: Context) {
    private var surface: Surface? = null
    private var mp: MediaPlayer? = null
    private var loadedUri: String? = null
    /** MOV の無圧縮の音（MediaPlayer が鳴らせない）を鳴らす */
    private var lpcm: com.myfilmcamera.gallery.LpcmPlayback? = null
    private var prepared = false
    private var pendingSeekMs = -1L
    private var startWhenReady = false
    /** 素材の最後まで再生した（片の終わりが素材の終わりのとき） */
    @Volatile private var completed = false
    var playing by mutableStateOf(false)
        private set
    /** 再生中の片 */
    private var seg = 0
    private var edit: EditState? = null

    fun view(ctx: Context, onReady: () -> Unit): TextureView = TextureView(ctx).apply {
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { surface = Surface(st); onReady() }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { release(); surface = null; return true }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    /** できあがりの時刻 t のコマを映す（止まったまま） */
    fun show(e: EditState, t: Long) {
        edit = e
        if (e.segments.isEmpty()) return
        val (i, off) = e.locate(t)
        seg = i
        val s = e.segments[i]
        load(e.sources[s.src].uri, (s.inUs + off) / 1000)
    }

    fun play(e: EditState, t: Long) {
        show(e, if (t >= e.totalUs - 50_000) 0 else t)
        playing = true
        val p = mp
        if (p != null && prepared) p.start() else startWhenReady = true
    }

    fun pause() {
        playing = false
        startWhenReady = false
        runCatching { mp?.let { if (it.isPlaying) it.pause() } }
        lpcm?.follow(false, 0)
    }

    /** 再生中の位置（できあがりの時刻）。片の終わりなら次の片へ移す */
    fun position(e: EditState): Long? {
        val p = mp ?: return null
        if (!prepared || e.segments.isEmpty()) return null
        val i = seg.coerceIn(0, e.segments.size - 1)
        val s = e.segments[i]
        val cur = runCatching { p.currentPosition.toLong() * 1000 }.getOrNull() ?: return null
        lpcm?.follow(runCatching { p.isPlaying }.getOrDefault(false), cur / 1000)
        if (cur >= s.outUs - 20_000 || completed) {
            completed = false
            if (i + 1 >= e.segments.size) { pause(); return e.totalUs }
            seg = i + 1
            val n = e.segments[seg]
            load(e.sources[n.src].uri, n.inUs / 1000)
            if (prepared) mp?.start() else startWhenReady = true
            return e.segStartUs(seg)
        }
        return e.segStartUs(i) + (cur - s.inUs).coerceIn(0L, s.lenUs)
    }

    private fun load(uri: String, ms: Long) {
        val sf = surface ?: return
        if (uri == loadedUri && mp != null) {
            if (prepared) mp?.seekTo(ms, MediaPlayer.SEEK_CLOSEST) else pendingSeekMs = ms
            return
        }
        runCatching { mp?.release() }
        lpcm?.close()
        lpcm = com.myfilmcamera.gallery.LpcmPlayback(context, Uri.parse(uri)).let { if (it.active) it else { it.close(); null } }
        prepared = false
        completed = false
        loadedUri = uri
        pendingSeekMs = ms
        val p = MediaPlayer()
        mp = p
        runCatching {
            p.setDataSource(context, Uri.parse(uri))
            p.setSurface(sf)
            p.setOnCompletionListener { if (mp === it && playing) completed = true }
            p.setOnPreparedListener {
                if (mp !== it) return@setOnPreparedListener
                prepared = true
                it.seekTo(pendingSeekMs.coerceAtLeast(0L), MediaPlayer.SEEK_CLOSEST)
                if (startWhenReady) { startWhenReady = false; it.start() }
            }
            p.prepareAsync()
        }.onFailure { runCatching { p.release() }; mp = null; loadedUri = null }
    }

    fun release() {
        runCatching { mp?.release() }
        mp = null
        lpcm?.close(); lpcm = null
        loadedUri = null
        prepared = false
        playing = false
    }
}
