package com.myfilmcamera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * 画面をまたいで使う部品（閲覧・編集・撮影で同じ見た目と同じ手触りにする）
 */

internal val KeyOff = Color(0xFF242424)
internal val KeyEdge = Color(0xFF3E3E3E)
internal val Disabled = Color(0xFF555555)
internal val Danger = Color(0xFFE5483B)

/** ボタンの地：選んでいると青、ふだんは暗い灰色 */
internal fun Modifier.keyFrame(selected: Boolean, enabled: Boolean, corner: Dp, onClick: () -> Unit): Modifier =
    clip(RoundedCornerShape(corner))
        .background(if (selected) Accent.copy(alpha = 0.3f) else KeyOff)
        .border(1.dp, if (selected) Accent else KeyEdge, RoundedCornerShape(corner))
        .clickable(enabled = enabled, onClick = onClick)

/** 文字のボタン（閲覧・編集の操作の列） */
@Composable
internal fun PanelButton(
    label: String,
    enabled: Boolean = true,
    active: Boolean = false,
    danger: Boolean = false,
    height: Dp = 44.dp,
    fontSize: TextUnit = 15.sp,
    corner: Dp = 8.dp,
    maxLines: Int = Int.MAX_VALUE,
    onClick: () -> Unit,
) {
    Box(Modifier.fillMaxWidth().height(height).keyFrame(active, enabled, corner, onClick), contentAlignment = Alignment.Center) {
        Text(
            label, fontSize = fontSize, fontWeight = FontWeight.Bold, maxLines = maxLines,
            color = when { !enabled -> Disabled; danger -> Danger; else -> Ink },
        )
    }
}

/** 上に出す短い知らせ */
@Composable
internal fun Note(text: String, modifier: Modifier) {
    Text(
        text, color = Ink, fontSize = 14.sp,
        modifier = modifier.padding(top = 12.dp)
            .background(Color(0xCC000000), RoundedCornerShape(4.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/**
 * 押してから離すまで、指の位置を onTrack に渡し続ける（ゲージ・スライダー用）。
 * first は押した瞬間だけ true。触れたイベントは消費して、後ろの部品に渡さない
 */
internal suspend fun PointerInputScope.trackPress(onTrack: (pos: Offset, first: Boolean) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        onTrack(down.position, true)
        down.consume()
        while (true) {
            val c = awaitPointerEvent().changes.firstOrNull() ?: break
            if (!c.pressed) break
            onTrack(c.position, false)
            c.consume()
        }
    }
}
