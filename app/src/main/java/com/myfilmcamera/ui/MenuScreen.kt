package com.myfilmcamera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** MENUの1行 */
sealed class MenuEntry {
    class Header(val text: String) : MenuEntry()
    /** 選択肢。caption は行の下に小さく出す説明・状態 */
    class Choice(val item: FuncItem, val enabled: Boolean = true, val caption: String? = null) : MenuEntry()
    /** ボタンの行 */
    class Buttons(val name: String, val buttons: List<Pair<String, () -> Unit>>, val enabled: Boolean = true, val caption: String? = null) : MenuEntry()
}

/** MENUの中身：左右2列と、右端の列に出すカメラの情報 */
class MenuLayout(val left: List<MenuEntry>, val right: List<MenuEntry>, val info: List<Pair<String, String>>)

/**
 * MENU：動画の設定（映像・音声・タイムコード）、写真の画素数、閲覧・編集、カメラの情報。
 * スクロールしないよう2列に並べ、右端の列（右手側）に閉じる・閲覧のボタンとカメラの情報を置く。
 */
@Composable
fun MenuScreen(layout: MenuLayout, version: String, onGallery: () -> Unit, onClose: () -> Unit) {
    Row(
        Modifier.fillMaxSize()
            .background(Color(0xF2101010))
            // 後ろの撮影画面に触れが抜けないようにする
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        MenuColumn(layout.left, Modifier.weight(1f))
        MenuColumn(layout.right, Modifier.weight(1f))
        Column(
            Modifier.width(184.dp).fillMaxHeight().background(Body).verticalScroll(rememberScrollState()).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BigKey("閉じる", onClick = onClose)
            BigKey("写真・動画を見る", accent = true, onClick = onGallery)
            Text("カメラの情報", color = Accent, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
            layout.info.forEach { (k, v) ->
                Column {
                    Text(k, color = Quiet, fontSize = 12.sp, lineHeight = 14.sp)
                    Text(v, color = Ink, fontSize = 13.sp, lineHeight = 16.sp)
                }
            }
            Text("バージョン $version", color = Quiet, fontSize = 12.sp)
        }
    }
}

@Composable
private fun MenuColumn(entries: List<MenuEntry>, modifier: Modifier) {
    Column(
        modifier.fillMaxHeight().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        entries.forEach { e ->
            when (e) {
                is MenuEntry.Header -> Text(e.text, color = Accent, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 2.dp))
                is MenuEntry.Choice -> {
                    RowFrame(e.item.name, e.enabled) {
                        e.item.options.forEachIndexed { i, label ->
                            Chip(label, selected = i == e.item.selected, enabled = e.enabled) { e.item.onSelect(i) }
                        }
                    }
                    e.caption?.let { Caption(it) }
                }
                is MenuEntry.Buttons -> {
                    RowFrame(e.name, e.enabled) {
                        e.buttons.forEach { (label, action) -> Chip(label, selected = false, enabled = e.enabled, onClick = action) }
                    }
                    e.caption?.let { Caption(it) }
                }
            }
        }
    }
}

@Composable
private fun RowFrame(name: String, enabled: Boolean, chips: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(name, color = if (enabled) Ink else Quiet, fontSize = 16.sp, maxLines = 1, modifier = Modifier.width(100.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { chips() }
    }
}

@Composable
private fun Caption(text: String) =
    Text(text, color = Quiet, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 2, modifier = Modifier.padding(start = 100.dp))

@Composable
private fun BigKey(label: String, accent: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(44.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (accent) Accent.copy(alpha = 0.25f) else Color(0xFF2A2A2A))
            .border(1.dp, if (accent) Accent else Color(0xFF555555), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(38.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) Accent.copy(alpha = 0.35f) else Color(0xFF262626))
            .border(if (selected) 2.dp else 1.dp, if (selected) Accent else Color(0xFF3A3A3A), RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (enabled) Ink else Color(0xFF666666), fontSize = 15.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, maxLines = 1)
    }
}
