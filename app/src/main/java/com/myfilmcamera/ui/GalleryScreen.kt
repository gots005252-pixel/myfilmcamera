package com.myfilmcamera.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.myfilmcamera.camera.Aspect
import com.myfilmcamera.gallery.MediaItem
import com.myfilmcamera.gallery.MediaLibrary
import com.myfilmcamera.gallery.PhotoEdit
import com.myfilmcamera.gallery.PhotoEditor
import com.myfilmcamera.gallery.VideoTrimmer
import com.myfilmcamera.record.Mp4Timecode
import com.myfilmcamera.record.Timecode
import com.myfilmcamera.record.VideoRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class Filter(val label: String) { ALL("すべて"), PHOTO("写真"), VIDEO("動画") }
private enum class Mode { GRID, VIEW, EDIT_PHOTO, TRIM }

/**
 * 撮影した写真・動画の一覧・閲覧・編集。操作はすべて右側の列に置く。
 * 編集は元のファイルを残し、新しいファイルとして保存する。
 */
@Composable
fun GalleryScreen(
    version: String,
    requestDelete: (List<Uri>, (Boolean) -> Unit) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf(Filter.ALL) }
    var index by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(Mode.GRID) }
    var note by remember { mutableStateOf<String?>(null) }
    /** 一覧で選んでいるもの（一括削除・一括共有）。null = 選んでいない */
    var selected by remember { mutableStateOf<Set<Uri>?>(null) }
    /** 編集中の動画（撮った順）。null = 編集していない */
    var editing by remember { mutableStateOf<List<MediaItem>?>(null) }

    LaunchedEffect(refresh) {
        items = MediaLibrary.list(context)
        loaded = true
    }
    LaunchedEffect(note) { if (note != null) { delay(3000); note = null } }

    val shown = when (filter) {
        Filter.ALL -> items
        Filter.PHOTO -> items.filter { !it.video }
        Filter.VIDEO -> items.filter { it.video }
    }
    val current = shown.getOrNull(index)

    editing?.let { list ->
        EditorScreen(list, onClose = { editing = null }, onExported = { msg ->
            editing = null; selected = null; note = msg; filter = Filter.ALL; index = 0; refresh++
        })
        return
    }

    BackHandler {
        when (mode) {
            Mode.GRID -> if (selected != null) selected = null else onClose()
            Mode.VIEW -> mode = Mode.GRID
            Mode.EDIT_PHOTO, Mode.TRIM -> mode = Mode.VIEW
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color(0xFF0C0C0C))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        when {
            mode == Mode.GRID || current == null -> GridPage(
                shown, loaded, filter, selected,
                onFilter = { filter = it; index = 0 },
                onOpen = { i -> index = i; mode = Mode.VIEW },
                onSelect = { selected = it },
                onDeleteSelected = {
                    val list = shown.filter { it.uri in selected.orEmpty() }.map { it.uri }
                    if (list.isNotEmpty()) requestDelete(list) { ok ->
                        if (ok) { note = "${list.size}件を削除しました"; selected = null; index = 0; refresh++ }
                    }
                },
                onShareSelected = { shareAll(context, shown.filter { it.uri in selected.orEmpty() }) },
                onEditSelected = {
                    val vids = shown.filter { it.video && it.uri in selected.orEmpty() }.sortedBy { it.dateMs }
                    if (vids.isNotEmpty()) editing = vids
                },
                onClose = onClose,
            )
            mode == Mode.VIEW -> ViewPage(
                item = current,
                hasPrev = index > 0, hasNext = index < shown.size - 1,
                onPrev = { index-- }, onNext = { index++ },
                onBack = { mode = Mode.GRID },
                onEdit = { mode = if (current.video) Mode.TRIM else Mode.EDIT_PHOTO },
                onEditVideo = { editing = listOf(current) },
                onShare = { share(context, current) },
                onDelete = {
                    requestDelete(listOf(current.uri)) { ok ->
                        if (ok) {
                            note = "削除しました"
                            if (index >= shown.size - 1) index = (shown.size - 2).coerceAtLeast(0)
                            if (shown.size <= 1) mode = Mode.GRID
                            refresh++
                        }
                    }
                },
            )
            mode == Mode.EDIT_PHOTO -> PhotoEditPage(
                item = current,
                onCancel = { mode = Mode.VIEW },
                onSave = { edit ->
                    scope.launch {
                        note = "保存しています…"
                        runCatching { PhotoEditor.save(context, current, edit, version) }
                            .onSuccess { note = "新しい写真として保存しました"; filter = Filter.ALL; index = 0; mode = Mode.VIEW; refresh++ }
                            .onFailure { note = "保存できません：${it.message}" }
                    }
                },
            )
            mode == Mode.TRIM -> TrimPage(
                item = current,
                onCancel = { mode = Mode.VIEW },
                onSave = { s, e ->
                    scope.launch {
                        note = "書き出しています…"
                        runCatching { VideoTrimmer.trim(context, current, s, e) }
                            .onSuccess { note = "新しい動画として保存しました"; filter = Filter.ALL; index = 0; mode = Mode.VIEW; refresh++ }
                            .onFailure { note = "書き出せません：${it.message}" }
                    }
                },
            )
        }
        note?.let {
            Text(
                it, color = Ink, fontSize = 14.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
                    .background(Color(0xCC000000), RoundedCornerShape(4.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

/** まとめて共有（写真と動画が混ざっていてもよい） */
private fun shareAll(context: Context, items: List<MediaItem>) {
    if (items.isEmpty()) return
    if (items.size == 1) { share(context, items[0]); return }
    val uris = ArrayList(items.map { it.uri })
    val type = when { items.all { it.video } -> "video/*"; items.none { it.video } -> "image/*"; else -> "*/*" }
    val send = Intent(Intent.ACTION_SEND_MULTIPLE).setType(type)
        .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = android.content.ClipData.newRawUri("", uris.first()).also { c -> uris.drop(1).forEach { c.addItem(android.content.ClipData.Item(it)) } }
    context.startActivity(Intent.createChooser(send, "共有").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private fun share(context: Context, item: MediaItem) {
    val send = Intent(Intent.ACTION_SEND)
        .setType(if (item.video) "video/mp4" else "image/jpeg")
        .putExtra(Intent.EXTRA_STREAM, item.uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "共有").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

// ============================================================ 共通部品

@Composable
private fun SideColumn(content: @Composable () -> Unit) {
    Column(
        Modifier.width(176.dp).fillMaxHeight().background(Body).verticalScroll(rememberScrollState()).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.End,
    ) { content() }
}

@Composable
private fun SideButton(label: String, enabled: Boolean = true, active: Boolean = false, danger: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(44.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) Accent.copy(alpha = 0.3f) else Color(0xFF242424))
            .border(1.dp, if (active) Accent else Color(0xFF3E3E3E), RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, fontSize = 15.sp, fontWeight = FontWeight.Bold,
            color = when { !enabled -> Color(0xFF555555); danger -> Color(0xFFE5483B); else -> Ink },
        )
    }
}

@Composable
private fun Label(text: String) = Text(text, color = Quiet, fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth())

private fun dateLabel(ms: Long) = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.JAPAN).format(Date(ms))

private fun timeLabel(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d", s / 60, s % 60) + String.format(Locale.US, ".%d", (ms % 1000) / 100)
}

// ============================================================ 一覧

@Composable
private fun GridPage(
    items: List<MediaItem>,
    loaded: Boolean,
    filter: Filter,
    selected: Set<Uri>?,
    onFilter: (Filter) -> Unit,
    onOpen: (Int) -> Unit,
    onSelect: (Set<Uri>?) -> Unit,
    onDeleteSelected: () -> Unit,
    onShareSelected: () -> Unit,
    onEditSelected: () -> Unit,
    onClose: () -> Unit,
) {
    val selecting = selected != null
    val sel = selected.orEmpty()
    Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxHeight()) {
            if (loaded && items.isEmpty()) {
                Text("まだありません", color = Quiet, fontSize = 16.sp, modifier = Modifier.align(Alignment.Center))
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(128.dp),
                modifier = Modifier.fillMaxSize().padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(items, key = { _, it -> it.uri.toString() }) { i, item ->
                    Thumb(
                        item, checked = if (selecting) item.uri in sel else null,
                        onClick = { if (selecting) onSelect(if (item.uri in sel) sel - item.uri else sel + item.uri) else onOpen(i) },
                        // 長押しで選び始める
                        onLongClick = { onSelect(sel + item.uri) },
                    )
                }
            }
        }
        SideColumn {
            if (!selecting) {
                SideButton("閉じる", onClick = onClose)
                Label("写真・動画 ${items.size}件")
                Filter.entries.forEach { f -> SideButton(f.label, active = f == filter) { onFilter(f) } }
                SideButton("選択", enabled = items.isNotEmpty()) { onSelect(emptySet()) }
            } else {
                SideButton("選択をやめる") { onSelect(null) }
                Label("${sel.size}件を選択中")
                val all = items.isNotEmpty() && sel.size >= items.size
                SideButton(if (all) "選択を解除" else "すべて選択") { onSelect(if (all) emptySet() else items.map { it.uri }.toSet()) }
                SideButton("共有", enabled = sel.isNotEmpty(), onClick = onShareSelected)
                val nVid = items.count { it.video && it.uri in sel }
                SideButton(if (nVid > 0) "動画を編集（${nVid}本）" else "動画を編集", enabled = nVid > 0, onClick = onEditSelected)
                SideButton("削除", enabled = sel.isNotEmpty(), danger = true, onClick = onDeleteSelected)
                Label("削除の前に確認が出ます")
            }
        }
    }
}

@Composable
private fun Thumb(item: MediaItem, checked: Boolean?, onClick: () -> Unit, onLongClick: () -> Unit) {
    val context = LocalContext.current
    val bmp by produceState<Bitmap?>(null, item.uri) { value = MediaLibrary.thumbnail(context, item, 256) }
    // 選択の状態が変わっても、押したときは最新の処理を呼ぶ
    val tap by rememberUpdatedState(onClick)
    val longTap by rememberUpdatedState(onLongClick)
    Box(
        Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(RoundedCornerShape(4.dp)).background(Color(0xFF1E1E1E))
            .then(if (checked == true) Modifier.border(3.dp, Accent, RoundedCornerShape(4.dp)) else Modifier)
            .pointerInput(item.uri) { detectTapGestures(onTap = { tap() }, onLongPress = { longTap() }) },
    ) {
        bmp?.let {
            Image(
                it.asImageBitmap(), null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (checked == false) 0.55f else 1f },
            )
        }
        if (item.video) {
            Text(
                "▶ ${timeLabel(item.durationMs).substringBefore('.')}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).background(Color(0x99000000), RoundedCornerShape(3.dp)).padding(horizontal = 4.dp),
            )
        }
        if (checked != null) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(5.dp).width(22.dp).height(22.dp).clip(RoundedCornerShape(11.dp))
                    .background(if (checked) Accent else Color(0x99000000)).border(2.dp, Color.White, RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) { if (checked) Text("✓", color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

// ============================================================ 閲覧

@Composable
private fun ViewPage(
    item: MediaItem,
    hasPrev: Boolean,
    hasNext: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onEditVideo: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val tc by produceState<String?>(null, item.uri) {
        value = if (!item.video) null else withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openFileDescriptor(item.uri, "r")?.use { pfd ->
                    Mp4Timecode.read(VideoRecorder.FdIo(pfd.fileDescriptor))?.let { (s, fps) -> Timecode.format(s, fps) }
                }
            }.getOrNull()
        }
    }
    val player = remember(item.uri) { PlayerState() }
    Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxHeight()) {
            if (item.video) VideoPane(item, player, Modifier.fillMaxSize()) else ZoomImage(item, Modifier.fillMaxSize())
        }
        SideColumn {
            SideButton("一覧へ", onClick = onBack)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { SideButton("◀", enabled = hasPrev, onClick = onPrev) }
                Box(Modifier.weight(1f)) { SideButton("▶", enabled = hasNext, onClick = onNext) }
            }
            if (item.video) SideButton(if (player.playing) "一時停止" else "再生", active = player.playing) { player.toggle() }
            SideButton(if (item.video) "トリミング" else "編集", onClick = onEdit)
            if (item.video) SideButton("動画を編集", onClick = onEditVideo)
            SideButton("共有", onClick = onShare)
            SideButton("削除", danger = true, onClick = onDelete)
            Label(item.name)
            Label(dateLabel(item.dateMs))
            if (item.width > 0) Label("${item.width}×${item.height}")
            tc?.let { Label("TC $it") }
        }
    }
}

/** 写真：ピンチで拡大、ダブルタップで元に戻す */
@Composable
private fun ZoomImage(item: MediaItem, modifier: Modifier) {
    val context = LocalContext.current
    val bmp by produceState<Bitmap?>(null, item.uri) {
        value = runCatching { PhotoEditor.decode(context, item.uri, 2560) }.getOrNull()
    }
    var scale by remember(item.uri) { mutableFloatStateOf(1f) }
    var ox by remember(item.uri) { mutableFloatStateOf(0f) }
    var oy by remember(item.uri) { mutableFloatStateOf(0f) }
    Box(
        modifier
            .pointerInput(item.uri) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 6f)
                    ox = if (scale == 1f) 0f else ox + pan.x
                    oy = if (scale == 1f) 0f else oy + pan.y
                }
            }
            .pointerInput(item.uri) { detectTapGestures(onDoubleTap = { scale = 1f; ox = 0f; oy = 0f }) },
        contentAlignment = Alignment.Center,
    ) {
        bmp?.let {
            Image(
                it.asImageBitmap(), null, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = ox; translationY = oy },
            )
        }
    }
}

// ============================================================ 動画の再生

/** MediaPlayer の状態（TextureView に描く） */
private class PlayerState {
    var player: MediaPlayer? = null
    var playing by mutableStateOf(false)
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)

    fun toggle() {
        val p = player ?: return
        if (p.isPlaying) { p.pause(); playing = false } else { p.start(); playing = true }
    }

    fun seekTo(ms: Long) {
        player?.seekTo(ms, MediaPlayer.SEEK_CLOSEST)
        positionMs = ms
    }

    fun pause() { player?.let { if (it.isPlaying) it.pause() }; playing = false }

    fun release() {
        runCatching { player?.release() }
        player = null
        playing = false
    }
}

@Composable
private fun VideoPane(item: MediaItem, state: PlayerState, modifier: Modifier, controls: Boolean = true) {
    val context = LocalContext.current
    // 縦位置の動画は回転情報を見て縦横を入れ替える
    val ratio by produceState(16f / 9f, item.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                MediaMetadataRetriever().use { r ->
                    r.setDataSource(context, item.uri)
                    val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toFloat() ?: 16f
                    val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toFloat() ?: 9f
                    val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    if (rot % 180 != 0) h / w else w / h
                }
            }.getOrDefault(16f / 9f)
        }
    }
    DisposableEffect(item.uri) { onDispose { state.release() } }
    LaunchedEffect(item.uri) {
        while (true) {
            state.player?.let { p -> runCatching { if (p.isPlaying) state.positionMs = p.currentPosition.toLong() } }
            delay(100)
        }
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                val mp = MediaPlayer()
                                runCatching {
                                    mp.setDataSource(ctx, item.uri)
                                    mp.setSurface(Surface(st))
                                    mp.setOnPreparedListener { p ->
                                        state.durationMs = p.duration.toLong()
                                        p.seekTo(1, MediaPlayer.SEEK_CLOSEST)   // 最初のコマを出す
                                    }
                                    mp.setOnCompletionListener { state.playing = false }
                                    mp.prepareAsync()
                                    state.player = mp
                                }.onFailure { mp.release() }
                            }
                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { state.release(); return true }
                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                        }
                    }
                },
                modifier = Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = true),
            )
        }
        if (controls) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(timeLabel(state.positionMs), color = Ink, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                Slider(
                    value = state.positionMs.toFloat(),
                    onValueChange = { state.seekTo(it.toLong()) },
                    valueRange = 0f..state.durationMs.coerceAtLeast(1L).toFloat(),
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                Text(timeLabel(state.durationMs), color = Quiet, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

// ============================================================ 写真の編集

@Composable
private fun PhotoEditPage(item: MediaItem, onCancel: () -> Unit, onSave: (PhotoEdit) -> Unit) {
    val context = LocalContext.current
    var edit by remember(item.uri) { mutableStateOf(PhotoEdit()) }
    val base by produceState<Bitmap?>(null, item.uri) {
        value = runCatching { PhotoEditor.decode(context, item.uri, 1600) }.getOrNull()
    }
    // 回転・切り抜きは縮小画像に実際にかけて見せる（保存と同じ処理）。色は表示側で重ねる
    val shown by produceState<Bitmap?>(null, base, edit.rotation, edit.crop) {
        val b = base
        value = if (b == null) null else withContext(Dispatchers.Default) { PhotoEditor.geometry(b, edit) }
    }
    Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxHeight().padding(8.dp), contentAlignment = Alignment.Center) {
            shown?.let {
                Image(
                    it.asImageBitmap(), null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
                    colorFilter = ColorFilter.colorMatrix(ColorMatrix(PhotoEditor.colorMatrix(edit))),
                )
            }
        }
        Column(
            Modifier.width(236.dp).fillMaxHeight().background(Body).verticalScroll(rememberScrollState()).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { SideButton("取消", onClick = onCancel) }
                Box(Modifier.weight(1f)) { SideButton("保存", enabled = edit.changed, active = edit.changed) { onSave(edit) } }
            }
            EditSlider("明るさ", edit.ev, -2f..2f, "%+.1f EV") { edit = edit.copy(ev = it) }
            EditSlider("コントラスト", edit.contrast, 0.5f..1.5f, "%.2f") { edit = edit.copy(contrast = it) }
            EditSlider("彩度", edit.saturation, 0f..2f, "%.2f", enabled = !edit.mono) { edit = edit.copy(saturation = it) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { SideButton("回転 ↻") { edit = edit.copy(rotation = (edit.rotation + 90) % 360) } }
                Box(Modifier.weight(1f)) { SideButton("白黒", active = edit.mono) { edit = edit.copy(mono = !edit.mono) } }
            }
            Text("切り抜き", color = Quiet, fontSize = 12.sp)
            val crops = listOf<Aspect?>(null) + Aspect.entries
            crops.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { a ->
                        Box(Modifier.weight(1f)) { SideButton(a?.label ?: "元", active = edit.crop == a) { edit = edit.copy(crop = a) } }
                    }
                    repeat(3 - row.size) { Box(Modifier.weight(1f)) {} }
                }
            }
            Text("元の写真は残し、新しい写真として保存します", color = Quiet, fontSize = 11.sp)
        }
    }
}

@Composable
private fun EditSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, fmt: String, enabled: Boolean = true, onChange: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(label, color = Ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text(String.format(Locale.US, fmt, value), color = Quiet, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, enabled = enabled, modifier = Modifier.height(32.dp))
    }
}

// ============================================================ 動画の切り出し

@Composable
private fun TrimPage(item: MediaItem, onCancel: () -> Unit, onSave: (Long, Long) -> Unit) {
    val player = remember(item.uri) { PlayerState() }
    val dur = (if (player.durationMs > 0) player.durationMs else item.durationMs).coerceAtLeast(1L).toFloat()
    // 長さは再生の準備ができた時点で正確な値に変わる。そのとき範囲を全体に戻す
    var range by remember(item.uri, dur) { mutableStateOf(0f..dur) }
    // 映像のキーフレームの時刻 [ms]。開始は再圧縮しないためキーフレームからになるので、その位置を見せる
    val context = LocalContext.current
    val keys by produceState(LongArray(0), item.uri) { value = VideoTrimmer.keyFramesMs(context, item.uri) }
    fun snapStart(ms: Float): Long = keys.lastOrNull { it <= ms + 1 }?.coerceAtLeast(0L) ?: ms.toLong()
    val realStart = snapStart(range.start)
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
            VideoPane(item, player, Modifier.weight(1f).fillMaxWidth(), controls = false)
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(timeLabel(realStart), color = Accent, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                var last by remember { mutableFloatStateOf(0f) }
                RangeSlider(
                    value = range,
                    onValueChange = { r ->
                        // 動かした方の端を映す
                        val startMoved = r.start != range.start
                        val moved = if (startMoved) snapStart(r.start).toFloat() else r.endInclusive
                        if (moved != last) { last = moved; player.pause(); player.seekTo(moved.toLong()) }
                        range = r
                    },
                    valueRange = 0f..dur,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                Text(timeLabel(range.endInclusive.toLong()), color = Accent, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            }
        }
        SideColumn {
            SideButton("取消", onClick = onCancel)
            SideButton(if (player.playing) "一時停止" else "再生", active = player.playing) {
                if (!player.playing && (player.positionMs < realStart || player.positionMs >= range.endInclusive)) player.seekTo(realStart)
                player.toggle()
            }
            SideButton("書き出す", active = true, enabled = range.endInclusive - realStart >= 300f) {
                onSave(realStart * 1000, (range.endInclusive * 1000).toLong())
            }
            Label("長さ ${timeLabel((range.endInclusive - realStart).toLong())}")
            Label("再圧縮しないので画質は落ちません。開始はキーフレーム（約1秒ごと）に合わせます（左の時刻が実際の開始）")
            Label("元の動画は残します")
        }
    }
    // 再生が終わりの位置を越えたら止める
    LaunchedEffect(item.uri) {
        while (true) {
            if (player.playing && player.positionMs >= range.endInclusive) player.pause()
            delay(50)
        }
    }
}
