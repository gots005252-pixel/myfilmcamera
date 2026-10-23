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
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** MENUの1行。行の名前はピクトグラム（icon） */
sealed class MenuEntry {
    /** まとまりの区切り（細い線） */
    object Divider : MenuEntry()
    /** 選択肢。caption は行の下に小さく出す状態（接続中のマイク、同期のずれなど） */
    class Choice(val icon: Picto, val item: FuncItem, val enabled: Boolean = true, val caption: String? = null) : MenuEntry()
    /** ボタンの行 */
    class Buttons(val icon: Picto, val buttons: List<Pair<String, () -> Unit>>, val enabled: Boolean = true, val caption: String? = null) : MenuEntry()
}

/** MENUの中身：左右2列と、右端の列に出すカメラの情報 */
class MenuLayout(val left: List<MenuEntry>, val right: List<MenuEntry>, val info: List<Pair<String, String>>)

/**
 * MENU：動画（映像・音声）・タイムコード・写真の画素数と、カメラの情報。
 * 行の名前はピクトグラムにして、2列に詰める。写真・動画の閲覧は操作部の再生ボタンで開く（ここには置かない）。
 * 閉じるは右上（右手側）。
 */
@Composable
fun MenuScreen(layout: MenuLayout, version: String, onClose: () -> Unit) {
    Row(
        Modifier.fillMaxSize()
            .background(Color(0xF2101010))
            // 後ろの撮影画面に触れが抜けないようにする
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        MenuColumn(layout.left, Modifier.weight(1f))
        MenuColumn(layout.right, Modifier.weight(1f))
        Column(
            Modifier.width(168.dp).fillMaxHeight().background(Body).verticalScroll(rememberScrollState()).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF2A2A2A))
                        .border(1.dp, Color(0xFF555555), RoundedCornerShape(10.dp))
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) { Pictogram(Picto.CLOSE, Ink, 24.dp) }
            }
            layout.info.forEach { (k, v) ->
                Column {
                    Text(k, color = Quiet, fontSize = 12.sp, lineHeight = 14.sp)
                    Text(v, color = Ink, fontSize = 13.sp, lineHeight = 16.sp)
                }
            }
            Text("v$version", color = Quiet, fontSize = 12.sp)
        }
    }
}

@Composable
private fun MenuColumn(entries: List<MenuEntry>, modifier: Modifier) {
    Column(
        modifier.fillMaxHeight().verticalScroll(rememberScrollState()).padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        entries.forEach { e ->
            when (e) {
                MenuEntry.Divider -> Box(Modifier.fillMaxWidth().padding(vertical = 2.dp).height(1.dp).background(Color(0xFF333333)))
                is MenuEntry.Choice -> {
                    RowFrame(e.icon, e.enabled) {
                        e.item.options.forEachIndexed { i, label ->
                            Chip(label, selected = i == e.item.selected, enabled = e.enabled) { e.item.onSelect(i) }
                        }
                    }
                    e.caption?.let { Caption(it) }
                }
                is MenuEntry.Buttons -> {
                    RowFrame(e.icon, e.enabled) {
                        e.buttons.forEach { (label, action) -> Chip(label, selected = false, enabled = e.enabled, onClick = action) }
                    }
                    e.caption?.let { Caption(it) }
                }
            }
        }
    }
}

@Composable
private fun RowFrame(icon: Picto, enabled: Boolean, chips: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(40.dp)) { Pictogram(icon, if (enabled) Ink else Color(0xFF666666), 26.dp) }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { chips() }
    }
}

@Composable
private fun Caption(text: String) =
    Text(text, color = Quiet, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 2, modifier = Modifier.padding(start = 40.dp))

@Composable
private fun Chip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(40.dp)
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
