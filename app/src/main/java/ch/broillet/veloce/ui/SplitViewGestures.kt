package ch.broillet.veloce.ui

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput

@Composable
internal fun Modifier.splitViewSwipe(enabled: Boolean, drag: (Float) -> Unit, finish: (Boolean) -> Unit): Modifier {
    val onDrag by rememberUpdatedState(drag)
    val onFinish by rememberUpdatedState(finish)
    return if (!enabled) this else pointerInput(Unit) {
        detectHorizontalDragGestures(
            onDragEnd = { onFinish(true) },
            onDragCancel = { onFinish(false) },
        ) { change, amount ->
            change.consume()
            onDrag(amount)
        }
    }
}
