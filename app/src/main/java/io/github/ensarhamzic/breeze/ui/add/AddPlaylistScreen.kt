package io.github.ensarhamzic.breeze.ui.add

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.ensarhamzic.breeze.R
import io.github.ensarhamzic.breeze.data.db.PlaylistKind
import io.github.ensarhamzic.breeze.data.xtream.LoadError
import io.github.ensarhamzic.breeze.ui.text

private val fieldShape = RoundedCornerShape(14.dp)
private val segmentShape = RoundedCornerShape(11.dp)

/** A form as wide as a tablet would be hard to read. */
private val maxFormWidth = 480.dp

/** Below this height the button scrolls with the fields, or it would leave them too little room. */
private val minPinnedHeight = 360.dp

/** From this size on the whole form fits, and a button at the far end would be lost. */
private val roomyWidth = 600.dp
private val roomyHeight = 700.dp

/** [onFinished] is called once, after the playlist is saved or turns out to be gone. Without [onBack] this is the first screen. */
@Composable
fun AddPlaylistScreen(model: AddPlaylistViewModel, onBack: (() -> Unit)? = null, onFinished: (FormResult) -> Unit) {
    val state = model.state
    val finish by rememberUpdatedState(onFinished)
    LaunchedEffect(state.result) { state.result?.let { finish(it) } }
    BackHandler(enabled = state.checking) { model.cancel() }
    if (state.loading) return
    val focus = LocalFocusManager.current
    val submit = {
        // Otherwise it would jump to another control when the fields are locked.
        focus.clearFocus()
        model.submit()
    }

    // The navigation bar is left to the button at the end, so that the form scrolls behind the bar.
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(sides).imePadding(), Alignment.TopCenter) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val roomy = maxWidth >= roomyWidth && maxHeight >= roomyHeight * fontScale
        val pinned = maxHeight >= minPinnedHeight * fontScale && !roomy
        Column(Modifier.widthIn(max = maxFormWidth).fillMaxHeight()) {
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, top = if (onBack != null) 4.dp else if (pinned || roomy) 44.dp else 20.dp, end = 20.dp),
            ) {
                if (onBack != null) {
                    // So that the arrow, not the edge of the button, is above the text.
                    IconButton({ if (state.checking) model.cancel() else onBack() }, Modifier.offset(x = (-12).dp).size(48.dp)) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back), Modifier.size(24.dp))
                    }
                }
                Form(state, model, submit)
                if (!pinned) Submit(state, submit)
            }
            if (pinned) Submit(state, submit, Modifier.padding(horizontal = 20.dp))
        }
    }
}

@Composable
private fun Form(state: FormState, model: AddPlaylistViewModel, onSubmit: () -> Unit) {
    Text(
        stringResource(if (state.editing) R.string.edit_title else R.string.add_title),
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineSmall,
    )
    Text(
        stringResource(if (state.loginLost) R.string.enter_login_again else R.string.add_hint),
        Modifier.padding(top = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
    KindChoice(state.kind, enabled = !state.checking, model::setKind)

    val enabled = !state.checking
    val plain = KeyboardOptions(
        capitalization = KeyboardCapitalization.None,
        autoCorrectEnabled = false,
        imeAction = ImeAction.Next,
    )
    val address = plain.copy(keyboardType = KeyboardType.Uri)
    Field(
        label = stringResource(R.string.field_name),
        value = state.name,
        onChange = model::setName,
        enabled = enabled,
        placeholder = stringResource(R.string.field_name_optional),
        keyboard = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
    )
    when (state.kind) {
        PlaylistKind.XTREAM -> {
            Field(
                label = stringResource(R.string.field_server),
                value = state.server,
                onChange = model::setServer,
                onLeave = model::serverLeft,
                enabled = enabled,
                placeholder = stringResource(R.string.field_server_example),
                keyboard = address,
            )
            if (state.unencrypted) Unencrypted()
            Login(state, model, plain, onSubmit)
        }
        PlaylistKind.M3U -> {
            Field(
                label = stringResource(R.string.field_link),
                value = state.link,
                onChange = model::setLink,
                enabled = enabled,
                placeholder = stringResource(R.string.field_link_example),
                keyboard = address.copy(imeAction = ImeAction.Done),
                onDone = onSubmit,
            )
            if (state.unencrypted) Unencrypted()
        }
    }
}

@Composable
private fun Login(
    state: FormState,
    model: AddPlaylistViewModel,
    keyboard: KeyboardOptions,
    onSubmit: () -> Unit,
) {
    val error = if (state.wrongLogin) stringResource(LoadError.BAD_LOGIN.text) else null
    Field(
        label = stringResource(R.string.field_username),
        value = state.username,
        onChange = model::setUsername,
        enabled = !state.checking,
        error = error,
        contentType = ContentType.Username,
        keyboard = keyboard,
    )
    var shown by rememberSaveable { mutableStateOf(false) }
    Field(
        label = stringResource(R.string.field_password),
        value = state.password,
        onChange = model::setPassword,
        enabled = !state.checking,
        error = error,
        contentType = ContentType.Password,
        // The password type also keeps the keyboard from suggesting and learning it.
        keyboard = keyboard.copy(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        onDone = onSubmit,
        hidden = !shown,
        trailing = {
            IconButton(onClick = { shown = !shown }, enabled = !state.checking) {
                Icon(
                    painterResource(if (shown) R.drawable.ic_hide else R.drawable.ic_show),
                    stringResource(if (shown) R.string.hide_password else R.string.show_password),
                    Modifier.size(23.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
private fun KindChoice(kind: PlaylistKind, enabled: Boolean, onChoose: (PlaylistKind) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .padding(top = 20.dp, bottom = 14.dp)
            .fillMaxWidth()
            .background(colors.surface, fieldShape)
            .padding(4.dp)
            .selectableGroup(),
    ) {
        for (option in PlaylistKind.entries) {
            val selected = option == kind
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(segmentShape)
                    .background(if (selected) colors.surfaceVariant else Color.Transparent)
                    .selectable(selected, enabled, Role.RadioButton) { onChoose(option) }
                    .padding(horizontal = 4.dp, vertical = 10.dp),
                Alignment.Center,
            ) {
                Text(
                    stringResource(
                        when (option) {
                            PlaylistKind.XTREAM -> R.string.kind_xtream
                            PlaylistKind.M3U -> R.string.kind_m3u
                        },
                    ),
                    color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/** The label is inside the field, so a tap on it writes in the field and a screen reader says both. */
@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    enabled: Boolean,
    keyboard: KeyboardOptions,
    onDone: () -> Unit = {},
    onLeave: () -> Unit = {},
    placeholder: String = "",
    error: String? = null,
    contentType: ContentType? = null,
    hidden: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val border = when {
        error != null -> colors.error
        focused -> colors.onSurfaceVariant
        else -> Color.Transparent
    }
    Row(
        Modifier
            .padding(bottom = 10.dp)
            .fillMaxWidth()
            .background(colors.surface, fieldShape)
            .border(2.dp, border, fieldShape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier
                .weight(1f)
                .onFocusChanged {
                    if (focused && !it.isFocused) onLeave()
                    focused = it.isFocused
                }
                .semantics {
                    if (contentType != null) this.contentType = contentType
                    if (error != null) error(error)
                },
            enabled = enabled,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
            ),
            keyboardOptions = keyboard,
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            singleLine = true,
            visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
            cursorBrush = SolidColor(colors.onSurface),
        ) { input ->
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(
                    label,
                    color = if (error != null) colors.error else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                Box {
                    if (value.isEmpty()) {
                        Text(
                            placeholder,
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    input()
                }
            }
        }
        trailing?.invoke()
    }
}

@Composable
private fun Unencrypted() = Text(
    stringResource(R.string.unencrypted),
    Modifier.padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.bodySmall,
)

/** The main button, and under it what went wrong. */
@Composable
private fun Submit(state: FormState, onSubmit: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(state.error) {
        if (state.error == null) return@LaunchedEffect
        // Once the message has been laid out.
        withFrameNanos {}
        view.bringIntoView()
    }
    Column(
        modifier
            .fillMaxWidth()
            .bringIntoViewRequester(view)
            .navigationBarsPadding()
            .padding(top = 8.dp, bottom = 20.dp),
    ) {
        Button(
            onClick = onSubmit,
            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
            enabled = state.canSubmit,
            shape = fieldShape,
            colors = ButtonDefaults.buttonColors(
                disabledContainerColor = colors.surfaceVariant,
                disabledContentColor = colors.onSurfaceVariant,
            ),
            contentPadding = PaddingValues(15.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.checking) {
                    CircularProgressIndicator(
                        Modifier.size(18.dp),
                        color = colors.onSurfaceVariant,
                        strokeWidth = 2.dp,
                    )
                }
                Text(
                    stringResource(
                        when {
                            state.checking -> R.string.checking
                            state.editing -> R.string.save_button
                            else -> R.string.add_button
                        },
                    ),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        // Always there, because a screen reader announces a change in it, not its arrival.
        Box(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }) {
            state.error?.let {
                Column {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(it.text),
                        color = colors.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}
