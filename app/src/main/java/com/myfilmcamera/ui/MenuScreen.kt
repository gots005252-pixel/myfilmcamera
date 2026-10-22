package com.myfilmcamera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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

/**
 * MENU：撮影中にあまり変えない設定。文字を大きくし、選択肢はすべて並べて1タップで選ぶ。
 * 閉じるボタンは右上（右手側）。
 */
@Composable
fun MenuScreen(items: List<FuncItem>, version: String, onClose: () -> Unit) {
    Box(
        Modifier.fillMaxSize()
            .background(Color(0xF2101010))
            // 後ろの撮影画面に触れが抜けないようにする
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 140.dp, top = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("メニュー", color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            items.forEach { item -> MenuRow(item) }
            Text("バージョン $version", color = Quiet, fontSize = 13.sp)
        }
        Box(
            Modifier.align(Alignment.TopEnd).padding(16.dp)
                .width(108.dp).height(48.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF2A2A2A))
                .border(1.dp, Color(0xFF555555), RoundedCornerShape(24.dp))
                .clickable(onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            Text("閉じる", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun MenuRow(item: FuncItem) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(item.name, color = Ink, fontSize = 17.sp, modifier = Modifier.width(170.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item.options.forEachIndexed { i, label ->
                val sel = i == item.selected
                Box(
                    Modifier.height(44.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (sel) Accent.copy(alpha = 0.35f) else Color(0xFF262626))
                        .border(if (sel) 2.dp else 1.dp, if (sel) Accent else Color(0xFF3A3A3A), RoundedCornerShape(6.dp))
                        .clickable { item.onSelect(i) }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, color = Ink, fontSize = 16.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}
