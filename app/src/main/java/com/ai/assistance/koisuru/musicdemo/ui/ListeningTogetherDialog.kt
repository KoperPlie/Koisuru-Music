package com.ai.assistance.koisuru.musicdemo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import com.ai.assistance.koisuru.musicdemo.MusicRoomSnapshot
import com.ai.assistance.koisuru.musicdemo.MusicRoomStatus

@Composable
internal fun ListeningTogetherDialog(
    companionName: String,
    companionAvatar: String?,
    room: MusicRoomSnapshot?,
    interactionError: String = "",
    onRetry: () -> Unit,
    onInvite: () -> Unit,
    onEnd: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
            .background(colors.surface.copy(alpha = .93f))
            .musicGlass(raised = true).padding(22.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("一起听", Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                IconButton(onClick = onDismiss, Modifier.size(36.dp)) { Icon(Icons.Rounded.Close, "关闭") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(52.dp).clip(CircleShape).background(colors.primary.copy(alpha = .12f)), contentAlignment = Alignment.Center) {
                    ListeningTogetherAvatar(companionAvatar.takeIf { room?.status == MusicRoomStatus.ACCEPTED },
                        "共同听歌者头像", colors.primary, Modifier.fillMaxSize())
                }
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(companionName, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(room?.label ?: "等待角色同意", color = colors.onSurfaceVariant, fontSize = 12.sp)
                }
            }
            if (room?.response?.isNotBlank() == true) {
                Text(room.response, color = colors.onSurfaceVariant, fontSize = 13.sp)
            }
            if (interactionError.isNotBlank()) Text(interactionError, color = colors.error, fontSize = 12.sp)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (room?.status == MusicRoomStatus.FAILED) {
                    OutlinedButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text("重试角色判断") }
                }
                Button(onClick = onInvite, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(24.dp)) {
                    Text("邀请其他联系人")
                }
                TextButton(onClick = onEnd, modifier = Modifier.fillMaxWidth()) {
                    Text("结束一起听", color = colors.onSurfaceVariant)
                }
            }
        }
    }
}
