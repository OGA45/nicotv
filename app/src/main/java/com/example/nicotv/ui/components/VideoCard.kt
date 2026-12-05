package com.example.nicotv.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Size
import com.example.nicotv.data.model.VideoSummary

/** Thumbnails are decoded at this fixed small size (cards are ~210-240dp wide at 2x density). */
private const val THUMB_W = 400
private const val THUMB_H = 225

@Composable
fun Thumbnail(url: String?, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val req = remember(url) {
        ImageRequest.Builder(ctx).data(url).size(Size(THUMB_W, THUMB_H)).build()
    }
    AsyncImage(
        model = req,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.background(Color(0xFF12151B)),
    )
}

@Composable
fun VideoCard(
    video: VideoSummary,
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
            Thumbnail(video.thumbnailUrl, Modifier.fillMaxSize())
            Text(
                video.durationText,
                fontSize = 11.sp,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Color(0xCC000000))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
            val pos = video.playbackPositionSec
            if (pos != null && video.durationSec > 0) {
                val frac = (pos / video.durationSec).toFloat().coerceIn(0f, 1f)
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color(0x99000000))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(cs.primary))
                }
            }
        }
        Column(Modifier.padding(8.dp)) {
            Text(
                video.title,
                fontSize = 13.sp,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = cs.onSurface,
            )
            Text(
                "再生 ${formatCount(video.viewCount)}  コメ ${formatCount(video.commentCount)}",
                fontSize = 11.sp,
                maxLines = 1,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(video.registeredDateText, fontSize = 11.sp, maxLines = 1, color = cs.onSurfaceVariant)
        }
    }
}
