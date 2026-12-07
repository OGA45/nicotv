package com.example.nicotv.ui.live.list

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.example.nicotv.data.live.LiveProgramState
import com.example.nicotv.data.live.LiveProgramSummary
import com.example.nicotv.ui.components.Thumbnail
import com.example.nicotv.ui.components.formatCount

/** Same card style as VideoCard: 16:9 thumbnail with a state badge, then title / provider / counts / time. */
@Composable
fun ProgramCard(
    program: LiveProgramSummary,
    nowMs: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        modifier = modifier.onFocusChanged { if (it.isFocused) onFocused() },
        shape = CardDefaults.shape(RoundedCornerShape(8.dp)),
        colors = CardDefaults.colors(containerColor = cs.surface, focusedContainerColor = cs.surfaceVariant),
        border = CardDefaults.border(focusedBorder = Border(BorderStroke(3.dp, cs.primary), shape = RoundedCornerShape(8.dp))),
        scale = CardDefaults.scale(focusedScale = 1.05f),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            Thumbnail(program.thumbnailUrl, Modifier.fillMaxSize())
            programBadge(program.state)?.let { label ->
                Text(
                    label,
                    fontSize = 11.sp,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(badgeColor(program.state))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }
        }
        Column(Modifier.padding(8.dp)) {
            Text(program.title, fontSize = 13.sp, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, color = cs.onSurface)
            Text(
                program.providerName.orEmpty(),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(statsText(program), fontSize = 11.sp, maxLines = 1, color = cs.onSurfaceVariant)
            Text(programTimeText(program, nowMs), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = cs.onSurfaceVariant)
        }
    }
}

private fun badgeColor(state: LiveProgramState): Color = when (state) {
    LiveProgramState.ON_AIR -> Color(0xFFD32F2F)
    LiveProgramState.ENDED -> Color(0xFF546E7A)
    LiveProgramState.SCHEDULED -> Color(0xFFEF6C00)
    LiveProgramState.UNKNOWN -> Color.Transparent
}

/** "視聴 1.2万  コメ 3456"; blank (but one line high) when the list has no counts. */
private fun statsText(p: LiveProgramSummary): String = buildList {
    p.watchCount?.let { add("視聴 ${formatCount(it)}") }
    p.commentCount?.let { add("コメ ${formatCount(it)}") }
}.joinToString("  ").ifEmpty { " " }
