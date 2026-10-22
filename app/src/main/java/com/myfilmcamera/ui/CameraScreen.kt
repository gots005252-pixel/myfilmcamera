package com.myfilmcamera.ui

import android.opengl.GLSurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.myfilmcamera.camera.LiveInfo
import com.myfilmcamera.tone.ToneParams
import java.util.Locale
import kotlin.math.roundToLong

private val Ink = Color(0xFFE8E2D4)
private val Quiet = Color(0xFF9A958B)
private val Accent = Color(0xFF7FB2E5)
private val Panel = Color(0xFF1C1B1A)

/**
 * フェーズ1の撮影画面（横持ち）。
 * 左：プリセット、中央：プレビュー、右：露出補正とシャッター。
 * FUNCメニュー・ホイールなどキヤノン風の操作系はフェーズ2で置き換える。
 */
@Composable
fun CameraScreen(
    glView: GLSurfaceView,
    live: LiveInfo,
    tone: ToneParams,
    userEv: Float,
    busy: Boolean,
    message: String?,
    onTone: (ToneParams) -> Unit,
    onEv: (Float) -> Unit,
    onShutter: () -> Unit,
    onCapabilities: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左：プリセット
        Column(
            Modifier.width(112.dp).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            ToneParams.PRESETS.forEach { p ->
                Chip(p.name, selected = p == tone) { onTone(p) }
            }
        }

        // 中央：プレビュー
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(4f / 3f, matchHeightConstraintsFirst = true)) {
                AndroidView(factory = { glView }, modifier = Modifier.fillMaxSize())
                if (live.afLocked) {
                    Box(
                        Modifier.align(Alignment.Center).size(72.dp, 54.dp)
                            .border(2.dp, Color(0xFF3CC85A), RoundedCornerShape(4.dp))
                    )
                }
                Text(
                    "P  ${tone.name}",
                    color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
                )
                Text(
                    "${shutterText(live.exposureTimeNs)}   ISO ${live.iso ?: "-"}   ${evText(userEv)}",
                    color = Ink, fontSize = 13.sp,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
                )
                if (message != null) {
                    Text(
                        message, color = Ink, fontSize = 12.sp,
                        modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                            .background(Color(0x99000000), RoundedCornerShape(4.dp)).padding(6.dp),
                    )
                }
            }
        }

        // 右：露出補正・シャッター
        Column(
            Modifier.width(112.dp).fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Chip("＋", selected = false) { onEv((userEv + 1f / 3f).coerceAtMost(3f)) }
                Text(evText(userEv), color = Ink, fontSize = 15.sp, modifier = Modifier.padding(vertical = 6.dp))
                Chip("−", selected = false) { onEv((userEv - 1f / 3f).coerceAtLeast(-3f)) }
            }
            Box(
                Modifier.size(72.dp).clip(CircleShape)
                    .border(2.dp, Quiet, CircleShape)
                    .clickable(enabled = !busy, onClick = onShutter),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(54.dp).clip(CircleShape)
                        .background(if (busy) Quiet else Accent.copy(alpha = 0.35f))
                        .border(2.dp, Accent, CircleShape)
                )
            }
            Text(
                "機能確認", color = Quiet, fontSize = 12.sp,
                modifier = Modifier.clickable(onClick = onCapabilities).padding(6.dp),
            )
        }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) Accent.copy(alpha = 0.18f) else Panel)
            .border(if (selected) 2.dp else 1.dp, if (selected) Accent else Color(0xFF3A3834), RoundedCornerShape(6.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Ink, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

private fun evText(ev: Float): String {
    val r = Math.round(ev * 3) / 3f
    return if (abs0(r)) "±0.0" else String.format(Locale.US, "%+.1f", r)
}

private fun abs0(v: Float) = kotlin.math.abs(v) < 0.01f

private fun shutterText(ns: Long?): String {
    if (ns == null || ns <= 0) return "-"
    val sec = ns / 1e9
    return if (sec >= 0.5) String.format(Locale.US, "%.1f\"", sec) else "1/${(1 / sec).roundToLong()}"
}
