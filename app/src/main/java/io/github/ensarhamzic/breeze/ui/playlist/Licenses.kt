package io.github.ensarhamzic.breeze.ui.playlist

import android.content.res.Resources
import androidx.annotation.RawRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.ui.shell.rowShape

enum class License(val label: String, @param:RawRes val text: Int) {
    GPL("GNU General Public License 3.0", R.raw.license_gpl),
    APACHE("Apache License 2.0", R.raw.license_apache),
    OFL("SIL Open Font License 1.1", R.raw.license_ofl),
    BSD("BSD 3-Clause License", R.raw.license_bsd),
}

/** Something the app is made of. [groups] are its Maven groups, for the test that none is missing. */
internal class Part(val name: String, val license: License, vararg val groups: String, @param:StringRes val note: Int? = null)

internal val parts = listOf(
    Part("Breeze IPTV", License.GPL),
    Part("Onest", License.OFL, note = R.string.about_onest),
    Part("FFmpeg", License.GPL, "org.jellyfin.media3", note = R.string.about_ffmpeg),
    Part("AndroidX", License.APACHE, "androidx"),
    Part("Kotlin, Compose Multiplatform", License.APACHE, "org.jetbrains"),
    Part("OkHttp, Okio, Moshi", License.APACHE, "com.squareup"),
    Part("Coil", License.APACHE, "io.coil-kt"),
    Part("Guava, Accompanist", License.APACHE, "com.google"),
    Part("JSpecify", License.APACHE, "org.jspecify"),
    Part("Protocol Buffers", License.BSD, note = R.string.about_protobuf),
)

internal fun readLicense(resources: Resources, license: License): String =
    resources.openRawResource(license.text).bufferedReader().use { it.readText() }.replace("\r\n", "\n")

/** Without the line breaks for a page of paper, which would fall in odd places on a small screen. */
internal fun paragraphs(text: String): List<String> =
    text.split(Regex("""\n\s*\n""")).map { it.trim().replace(Regex("""\s+"""), " ") }.filter { it.isNotEmpty() }

/** What the app is made of. [onOpen] gets the license that was tapped. */
@Composable
fun LicensesScreen(onOpen: (License) -> Unit, onBack: () -> Unit) = Page(stringResource(R.string.licenses), onBack) {
    LazyColumn(contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
        items(parts) { part ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(rowShape)
                    .clickable(role = Role.Button) { onOpen(part.license) }
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                Arrangement.Center,
            ) {
                Text(part.name, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                for (line in listOfNotNull(part.note?.let { stringResource(it) }, part.license.label)) {
                    Text(line, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
fun LicenseTextScreen(license: License, onBack: () -> Unit) = Page(license.label, onBack) {
    val resources = LocalResources.current
    val text = remember(license) { paragraphs(readLicense(resources, license)) }
    LazyColumn(contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(text) { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
