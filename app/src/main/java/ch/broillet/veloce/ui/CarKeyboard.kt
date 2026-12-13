package ch.broillet.veloce.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.broillet.veloce.R
import ch.broillet.veloce.VeloceApplication
import kotlinx.coroutines.flow.MutableStateFlow

internal data class CarKeyboardRequest(val text: String, val hint: String, val change: (String) -> Unit,
    val submit: (String) -> Unit, val submitLabel: Int = R.string.search)

internal val LocalCarKeyboard = staticCompositionLocalOf<(CarKeyboardRequest) -> Unit> { {} }

internal class PassengerInput(val hint: String, initial: String, val submitLabel: Int, val submit: (String) -> Unit) {
    val text = MutableStateFlow(initial)
}

@Composable
internal fun CarKeyboardHost(navigation: CarNavigation, content: @Composable () -> Unit) {
    var request by remember { mutableStateOf<CarKeyboardRequest?>(null) }
    SideEffect { navigation.dismissKeyboard = if (request != null) ({ request = null }) else null }
    DisposableEffect(navigation) { onDispose { navigation.dismissKeyboard = null } }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalCarKeyboard provides { request = it }, content = content)
        request?.let { input ->
            CarOverlay({ request = null }) {
                key(input) { CarKeyboard(input, { request = null }, Modifier.align(Alignment.BottomCenter).padding(8.dp), navigation.realCar) }
            }
        }
    }
}

@Composable
internal fun CarOverlay(dismiss: () -> Unit, scrimAlpha: Float = .72f, content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = scrimAlpha))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = dismiss))
        content()
    }
}

@Composable
internal fun CarKeyboard(request: CarKeyboardRequest, close: () -> Unit, modifier: Modifier, realCar: Boolean = false) {
    var value by remember { mutableStateOf(TextFieldValue(request.text, TextRange(request.text.length))) }
    var upper by remember { mutableStateOf(false) }
    var symbols by remember { mutableStateOf(false) }
    val layout = rememberPhoneKeyboardLayout()
    val focus = remember { FocusRequester() }
    val app = if (realCar) LocalContext.current.applicationContext as VeloceApplication else null
    val passenger = remember(request) { PassengerInput(request.hint, request.text, request.submitLabel) { text ->
        request.change(text)
        request.submit(text)
        close()
    } }
    DisposableEffect(app, passenger) {
        app?.passengerInput?.value = passenger
        onDispose { app?.passengerInput?.compareAndSet(passenger, null) }
    }
    LaunchedEffect(passenger) {
        passenger.text.collect { text ->
            if (value.text != text) {
                value = TextFieldValue(text, TextRange(text.length))
                request.change(text)
            }
        }
    }
    fun replace(text: String) {
        val start = value.selection.min
        val end = value.selection.max
        val updated = value.text.replaceRange(start, end, text).take(200)
        value = TextFieldValue(updated, TextRange((start + text.length).coerceAtMost(updated.length)))
        passenger.text.value = updated
        request.change(updated)
    }
    fun erase() {
        if (value.selection.collapsed && value.selection.start > 0) {
            val end = value.selection.start
            value = value.copy(selection = TextRange(value.text.offsetByCodePoints(end, -1), end))
        }
        replace("")
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Surface(modifier.widthIn(max = 1120.dp).fillMaxWidth().heightIn(max = 360.dp).onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) false
        else when (event.nativeKeyEvent.keyCode) {
            android.view.KeyEvent.KEYCODE_DEL -> { erase(); true }
            android.view.KeyEvent.KEYCODE_ENTER -> { request.submit(value.text); close(); true }
            else -> event.nativeKeyEvent.unicodeChar.takeIf { it > 0 && !Character.isISOControl(it) }?.let {
                replace(String(Character.toChars(it))); true
            } ?: false
        }
    }.focusRequester(focus).focusable(), shape = CarPanelShape,
        color = MaterialTheme.colorScheme.surfaceContainer) {
        BoxWithConstraints(Modifier.padding(8.dp)) {
            val spacing = if (maxWidth < 560.dp) 2.dp else 6.dp
            val keyHeight = ((maxHeight - 56.dp - spacing * 4) / 4).coerceIn(0.dp, 68.dp)
            val rows = if (symbols) listOf("1234567890", "@#€%&*()-", "!\"':;/?.,") else layout.rows
            val columns = maxOf(rows[0].length, rows[1].length, rows[2].length + if (symbols) 1 else 2)
            Column(verticalArrangement = Arrangement.spacedBy(spacing)) {
                Row(Modifier.height(56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextField(value, { value = it }, Modifier.weight(1f), readOnly = true, singleLine = true, shape = RoundedCornerShape(16.dp),
                        placeholder = { Text(request.hint) }, textStyle = MaterialTheme.typography.titleLarge)
                    GlassIconButton(CarSymbol.Close, stringResource(R.string.close_keyboard), close, size = 56.dp, opacity = 0f)
                }
                rows.forEachIndexed { index, letters ->
                    val controls = if (index != 2) 0 else if (symbols) 1 else 2
                    val inset = (columns - letters.length - controls) / 2f
                    Row(Modifier.fillMaxWidth().height(keyHeight), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                        if (inset > 0) Spacer(Modifier.weight(inset))
                        if (index == 2 && !symbols) KeyboardKey("", { upper = !upper }, Modifier.weight(1f).fillMaxHeight(), upper,
                            stringResource(R.string.keyboard_shift), CarSymbol.Shift)
                        letters.forEach { letter ->
                            val text = if (upper) letter.toString().uppercase(layout.locale) else letter.toString()
                            KeyboardKey(text, { replace(text) }, Modifier.weight(1f).fillMaxHeight())
                        }
                        if (index == 2) KeyboardKey("", ::erase, Modifier.weight(1f).fillMaxHeight(),
                            label = stringResource(R.string.keyboard_delete), symbol = CarSymbol.Backspace)
                        if (inset > 0) Spacer(Modifier.weight(inset))
                    }
                }
                Row(Modifier.fillMaxWidth().height(keyHeight), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                    KeyboardKey(if (symbols) "ABC" else "123", { symbols = !symbols }, Modifier.weight(1.5f).fillMaxHeight())
                    KeyboardKey(stringResource(R.string.keyboard_space), { replace(" ") }, Modifier.weight(5.5f).fillMaxHeight())
                    KeyboardKey(stringResource(request.submitLabel), { request.submit(value.text); close() },
                        Modifier.weight(3f).fillMaxHeight(), selected = true)
                }
            }
        }
    }
}

@Composable
private fun KeyboardKey(text: String, click: () -> Unit, modifier: Modifier, selected: Boolean = false, label: String = text, symbol: CarSymbol? = null) {
    Surface(click, modifier.semantics { contentDescription = label }, shape = RoundedCornerShape(12.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface) {
        Box(contentAlignment = Alignment.Center) {
            if (symbol != null) CarGlyph(symbol, Modifier.size(28.dp), LocalContentColor.current)
            else Text(text, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
