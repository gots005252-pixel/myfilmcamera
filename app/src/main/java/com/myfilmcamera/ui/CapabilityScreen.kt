package com.myfilmcamera.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 実機の対応状況の一覧。「コピー」で全文をクリップボードへ（開発時の確認用）。
 */
@Composable
fun CapabilityScreen(rows: List<Pair<String, String>>, text: String, onClose: () -> Unit) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(Color(0xFF111110)).padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Text("機能確認", color = Color(0xFFE8E2D4), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (copied) "コピーしました" else "コピー",
                color = Color(0xFF7FB2E5), fontSize = 15.sp,
                modifier = Modifier.clickable {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("MyFilmCamera capabilities", text))
                    copied = true
                },
            )
            Text("閉じる", color = Color(0xFF7FB2E5), fontSize = 15.sp, modifier = Modifier.clickable(onClick = onClose))
        }
        LazyColumn(Modifier.padding(top = 12.dp)) {
            items(rows) { (k, v) ->
                Row(Modifier.padding(vertical = 3.dp)) {
                    Text(k, color = Color(0xFF9A958B), fontSize = 12.sp, modifier = Modifier.width(260.dp))
                    Text(v, color = Color(0xFFE8E2D4), fontSize = 12.sp)
                }
            }
        }
    }
}
