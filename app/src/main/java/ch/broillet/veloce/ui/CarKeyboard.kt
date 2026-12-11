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
                key(input) { CarKeyboard(input, { request = null }, navigation.realCar) }
            }
        }
    }
}

@Composable
internal fun CarOverlay(dismiss: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .72f))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = dismiss))
        content()
    }
}

@Composable
private fun CarKeyboard(request: CarKeyboardRequest, close: () -> Unit, realCar: Boolean) {
    var value by remember { mutableStateOf(TextFieldValue(request.text, TextRange(request.text.length))) }
    var upper by remember { mutableStateOf(false) }
    var symbols by remember { mutableStateOf(false) }
    val layout = rememberPhoneKeyboardLayout()
    val focus = remember { FocusRequester() }
    val app = LocalContext.current.applicationContext as VeloceApplication
    val passenger = remember(request) { PassengerInput(request.hint, request.text, request.submitLabel) { text ->
        request.change(text)
        request.submit(text)
        close()
    } }
    DisposableEffect(app, passenger, realCar) {
        if (realCar) app.passengerInput.value = passenger
        onDispose { app.passengerInput.compareAndSet(passenger, null) }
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
    Surface(Modifier.padding(12.dp).widthIn(max = 900.dp).fillMaxWidth().onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) false
        else when (event.nativeKeyEvent.keyCode) {
            android.view.KeyEvent.KEYCODE_DEL -> { erase(); true }
            android.view.KeyEvent.KEYCODE_ENTER -> { request.submit(value.text); close(); true }
            else -> event.nativeKeyEvent.unicodeChar.takeIf { it > 0 && !Character.isISOControl(it) }?.let {
                replace(String(Character.toChars(it))); true
            } ?: false
        }
    }.focusRequester(focus).focusable(), shape = RoundedCornerShape(36.dp),
        color = MaterialTheme.colorScheme.surfaceContainer) {
        BoxWithConstraints(Modifier.padding(16.dp)) {
            val keyHeight = ((maxHeight - 164.dp) / 4).coerceIn(40.dp, 76.dp)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextField(value, { value = it }, Modifier.weight(1f), readOnly = true, singleLine = true, shape = RoundedCornerShape(20.dp),
                        placeholder = { Text(request.hint) }, textStyle = MaterialTheme.typography.titleLarge)
                    GlassIconButton(CarSymbol.Close, stringResource(R.string.close_keyboard), close)
                }
                val rows = if (symbols) listOf("1234567890", "@#€%&*()-", "!\"':;/?.,")
                    else layout.rows
                rows.forEachIndexed { index, letters ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = if (index == 1) 20.dp else 0.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (index == 2 && !symbols) KeyboardKey("", { upper = !upper }, Modifier.weight(1.3f).height(keyHeight), upper,
                            stringResource(R.string.keyboard_shift), CarSymbol.Shift)
                        letters.forEach { letter ->
                            val text = if (upper) letter.toString().uppercase(layout.locale) else letter.toString()
                            KeyboardKey(text, { replace(text) }, Modifier.weight(1f).height(keyHeight))
                        }
                        if (index == 2) KeyboardKey("", ::erase, Modifier.weight(1.3f).height(keyHeight),
                            label = stringResource(R.string.keyboard_delete), symbol = CarSymbol.Backspace)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KeyboardKey(if (symbols) "ABC" else "123", { symbols = !symbols }, Modifier.weight(1.3f).height(keyHeight))
                    KeyboardKey(layout.locale.getDisplayLanguage(layout.locale), { replace(" ") }, Modifier.weight(4f).height(keyHeight),
                        label = stringResource(R.string.keyboard_space))
                    KeyboardKey(stringResource(request.submitLabel), { request.submit(value.text); close() },
                        Modifier.weight(2f).height(keyHeight), selected = true)
                }
            }
        }
    }
}

@Composable
private fun KeyboardKey(text: String, click: () -> Unit, modifier: Modifier, selected: Boolean = false, label: String = text, symbol: CarSymbol? = null) {
    GlassSurface(modifier.semantics { contentDescription = label }, RoundedCornerShape(if (selected) 28.dp else 12.dp),
        onClick = click, selected = selected, opacity = 1f) {
        if (symbol != null) CarGlyph(symbol, Modifier.size(28.dp).align(Alignment.Center), LocalContentColor.current)
        else Text(text, Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleLarge)
    }
}
