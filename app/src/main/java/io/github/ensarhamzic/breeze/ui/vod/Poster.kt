package io.github.ensarhamzic.breeze.ui.vod

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import io.github.ensarhamzic.breeze.ui.shell.Pictures

internal val pictureShape = RoundedCornerShape(10.dp)

/** Calm, and dark enough for white text. */
private val posterColors = listOf(
    Color(0xFF2B4A5E), Color(0xFF7A5A24), Color(0xFF5A3E55), Color(0xFF96502F), Color(0xFF28655F), Color(0xFF4B5A38),
)

/** Always the same one for the same name. */
internal fun posterColor(name: String): Color = posterColors[Math.floorMod(name.hashCode(), posterColors.size)]

/**
 * The picture at [address], decoded for [size] and filling it. If there is none or it can't be loaded, the
 * [name] on a color. Its room is the same all the time.
 */
@Composable
internal fun Poster(name: String, address: String?, pictures: Pictures, size: DpSize, modifier: Modifier = Modifier) {
    var failed by remember(address, pictures.chance) { mutableStateOf(address == null || pictures.isDead(address)) }
    val hasPicture = !failed && address != null
    Box(
        modifier
            .fillMaxSize()
            .clip(pictureShape)
            .background(if (hasPicture) MaterialTheme.colorScheme.surfaceVariant else posterColor(name))
            // The name is read out already.
            .clearAndSetSemantics {},
        Alignment.BottomStart,
    ) {
        if (!hasPicture) {
            Text(
                name,
                Modifier.padding(9.dp),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            val context = LocalContext.current
            val density = LocalDensity.current
            val request = remember(address, size, density) {
                val (width, height) = with(density) { size.width.roundToPx() to size.height.roundToPx() }
                // Hardware bitmaps are sent to the graphics chip while it draws. On the emulator a fling stuttered because of it.
                ImageRequest.Builder(context).data(address).size(width, height).allowHardware(false).build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                imageLoader = pictures.loader,
                modifier = Modifier.fillMaxSize(),
                onError = {
                    pictures.died(address)
                    failed = true
                },
                contentScale = ContentScale.Crop,
            )
        }
    }
}
