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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** MENUの1行 */
sealed class MenuEntry {
    class Header(val text: String) : MenuEntry()
    class Choice(val item: FuncItem, val enabled: Boolean = true) : MenuEntry()
    class Action(val label: String, val onClick: () -> Unit, val enabled: Boolean = true) : MenuEntry()
    class Note(val text: String) : MenuEntry()
}

/**
 * MENU：撮影の設定は FUNC にまとめ、ここには動画の設定（音声・タイムコード）と
 * 写真・動画の閲覧・編集を置く。閉じる・閲覧のボタンは右側（右手側）。
 */
@Composable
fun MenuScreen(entries: List<MenuEntry>, version: String, onGallery: () -> Unit, onClose: () -> Unit) {
    Row(
        Modifier.fillMaxSize()
            .background(Color(0xF2101010))
            // 後ろの撮影画面に触れが抜けないようにする
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        Column(
            Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 16.dp, top = 14.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            entries.forEach { e ->
                when (e) {
                    is MenuEntry.Header -> Text(e.text, color = Accent, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                    is MenuEntry.Choice -> MenuRow(e.item, e.enabled)
                    is MenuEntry.Action -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(170.dp))
                        Chip(e.label, selected = false, enabled = e.enabled, onClick = e.onClick)
                    }
                    is MenuEntry.Note -> Row {
                        Box(Modifier.width(170.dp))
                        Text(e.text, color = Quiet, fontSize = 13.sp)
                    }
                }
            }
            Text("バージョン $version", color = Quiet, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        }
        Column(
            Modifier.width(176.dp).fillMaxHeight().background(Body).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BigKey("閉じる", onClick = onClose)
            BigKey("写真・動画を\n見る・編集", height = 72, accent = true, onClick = onGallery)
        }
    }
}

@Composable
private fun BigKey(label: String, height: Int = 48, accent: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(height.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (accent) Accent.copy(alpha = 0.25f) else Color(0xFF2A2A2A))
            .border(1.dp, if (accent) Accent else Color(0xFF555555), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold, lineHeight = 20.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
private fun MenuRow(item: FuncItem, enabled: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(item.name, color = if (enabled) Ink else Quiet, fontSize = 16.sp, modifier = Modifier.width(170.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item.options.forEachIndexed { i, label ->
                Chip(label, selected = i == item.selected, enabled = enabled) { item.onSelect(i) }
            }
        }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(42.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) Accent.copy(alpha = 0.35f) else Color(0xFF262626))
            .border(if (selected) 2.dp else 1.dp, if (selected) Accent else Color(0xFF3A3A3A), RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (enabled) Ink else Color(0xFF666666), fontSize = 15.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
    }
}
