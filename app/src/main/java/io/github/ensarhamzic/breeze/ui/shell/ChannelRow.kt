package io.github.ensarhamzic.breeze.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.transformations
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.Programme
import io.github.ensarhamzic.breeze.ui.theme.DarkTile
import io.github.ensarhamzic.breeze.ui.theme.LightTile
import kotlin.math.ceil

/** From this font size of the phone on, few names fit on one line. */
private const val LARGE_TEXT = 1.3f

private val logoSize = 46.dp
private val logoSpace = 4.dp
private val logoCorner = 12.dp
private val logoShape = RoundedCornerShape(logoCorner)

/** Around a row, for what is drawn when it is pressed. */
val rowShape = RoundedCornerShape(14.dp)

/**
 * A channel in a list, with [programme] as of [at] if it is known. With [mayHaveGuide] there is room
 * for one, so that the row does not grow when it arrives. That only makes a difference with large
 * text, which has two lines for each name: otherwise the logo is higher than the text. Without a program, [about] is in its place. [title] is the
 * [name] with parts of it marked. [isPlaying] marks the one that is watched. [hasArchive] says that past
 * programs can be watched. [trailing] is a button of 48 dp.
 */
@Composable
fun ChannelRow(
    name: String,
    logo: String?,
    pictures: Pictures,
    modifier: Modifier = Modifier,
    programme: Programme? = null,
    at: Long = 0,
    mayHaveGuide: Boolean = programme != null,
    about: String? = null,
    title: AnnotatedString? = null,
    isPlaying: Boolean = false,
    hasArchive: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val typography = MaterialTheme.typography
    val lines = linesOfName()
    val room = lineHeight(typography.bodySmall) * lines
    val below = programme?.title ?: about
    // What a program would add. The name is in the middle of it.
    val missing = if (!mayHaveGuide || programme != null) 0.dp else if (below == null) room + progressHeight else progressHeight
    Row(
        modifier
            .fillMaxWidth()
            .then(if (isPlaying) Modifier.background(MaterialTheme.colorScheme.surface, rowShape) else Modifier)
            .padding(horizontal = 8.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Logo(name, logo, pictures)
        Column(
            Modifier.weight(1f).padding(vertical = missing / 2),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title ?: AnnotatedString(name),
                    Modifier.weight(1f, fill = false),
                    color = if (isPlaying) MaterialTheme.colorScheme.primary else Color.Unspecified,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = lines,
                    overflow = TextOverflow.Ellipsis,
                    style = typography.bodyMedium,
                )
                if (hasArchive) {
                    Icon(
                        painterResource(R.drawable.ic_clock), stringResource(R.string.has_archive),
                        Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (below != null) {
                Text(
                    below,
                    // Only the least it can be: a set height would cut off the text if that were higher.
                    Modifier.heightIn(min = if (mayHaveGuide) room else 0.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = lines,
                    overflow = TextOverflow.Ellipsis,
                    style = typography.bodySmall,
                )
            }
            if (programme != null) Progress(progressOf(programme, at))
        }
        // A button is higher than the logo by the little that there is around the row anyway.
        if (trailing != null) {
            Box(Modifier.size(48.dp, logoSize).wrapContentSize(unbounded = true)) { trailing() }
        }
    }
}

/** What a row that is still being read looks like: as high as one with a short name and room for a program. */
@Composable
fun ChannelRowPlaceholder() {
    val typography = MaterialTheme.typography
    val text = lineHeight(typography.bodyMedium) + lineHeight(typography.bodySmall) * linesOfName() + progressHeight
    Box(Modifier.padding(horizontal = 8.dp, vertical = 9.dp).heightIn(min = text), Alignment.CenterStart) {
        Box(Modifier.size(logoSize).background(MaterialTheme.colorScheme.surface, logoShape))
    }
}

/** How many lines a name has in a list at most. */
@Composable
private fun linesOfName() = if (LocalDensity.current.fontScale >= LARGE_TEXT) 2 else 1

/** From 0 to 1, how much of [programme] is over at [at]. */
internal fun progressOf(programme: Programme, at: Long): Float {
    val length = programme.stop - programme.start
    return if (length <= 0) 0f else ((at - programme.start).toFloat() / length).coerceIn(0f, 1f)
}

/** With the space above it. With normal text, the lines and this are not higher than the logo. */
internal val progressHeight = 8.dp

/** How high one line is. Large text grows less than small text, and a line grows like its text. */
@Composable
internal fun lineHeight(style: TextStyle): Dp = with(LocalDensity.current) {
    ceil(style.fontSize.toPx() * style.lineHeight.value / style.fontSize.value).toDp()
}

/** How much of a program is over, or how much of a movie was watched. */
@Composable
internal fun Progress(done: Float) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val color = MaterialTheme.colorScheme.primary
    Box(
        Modifier.padding(top = progressHeight - 3.dp).fillMaxWidth().height(3.dp).drawBehind {
            val radius = CornerRadius(2.dp.toPx())
            drawRoundRect(track, cornerRadius = radius)
            drawRoundRect(color, size = Size(size.width * done, size.height), cornerRadius = radius)
        },
    )
}

/**
 * The logo, or the first letter of the name if there is none or it cannot be loaded. The tile behind it is
 * that of the theme, unless the logo would be hard to see on it.
 */
@Composable
internal fun Logo(name: String, address: String?, pictures: Pictures, size: Dp = logoSize) {
    var failed by remember(address, pictures.chance) { mutableStateOf(address == null || pictures.isDead(address)) }
    var tone by remember(address) { mutableStateOf(LogoTone.ANY) }
    val normalTile = MaterialTheme.colorScheme.surfaceVariant
    Box(
        Modifier
            .size(size)
            // Not clipped, because the space around the picture keeps it inside the corners.
            .drawBehind {
                // Read here, so that a logo that arrives only draws the tile again, in the same frame.
                val tile = when (tone) {
                    LogoTone.LIGHT -> DarkTile
                    LogoTone.DARK -> LightTile
                    LogoTone.ANY -> normalTile
                }
                drawRoundRect(tile, cornerRadius = CornerRadius(logoCorner.toPx()))
            }
            // The name is read out already.
            .clearAndSetSemantics {},
        Alignment.Center,
    ) {
        if (failed || address == null) {
            Text(
                remember(name) { firstLetter(name) },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            val context = LocalContext.current
            val pixels = with(LocalDensity.current) { (size - logoSpace * 2).roundToPx() }
            AsyncImage(
                model = remember(address, pixels) {
                    ImageRequest.Builder(context).data(address).size(pixels).transformations(pictures.tones).build()
                },
                contentDescription = null,
                imageLoader = pictures.loader,
                modifier = Modifier.fillMaxSize().padding(logoSpace),
                onSuccess = { tone = pictures.tones.of(it.result.image) },
                onError = {
                    pictures.died(address)
                    failed = true
                    tone = LogoTone.ANY
                },
                contentScale = ContentScale.Fit,
            )
        }
    }
}

/** The first letter or digit in [name], or nothing. */
internal fun firstLetter(name: String): String {
    var i = 0
    while (i < name.length) {
        val character = name.codePointAt(i)
        if (Character.isLetterOrDigit(character)) return String(Character.toChars(Character.toUpperCase(character)))
        i += Character.charCount(character)
    }
    return ""
}
