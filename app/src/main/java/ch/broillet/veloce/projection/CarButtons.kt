package ch.broillet.veloce.projection

import android.view.KeyEvent
import ch.broillet.veloce.protocol.Proto

class CarButtons(private val media: (Int) -> Unit, private val assistant: () -> Unit, private val call: ((Int) -> Unit)? = null) {
    private val pressed = mutableSetOf<Int>()

    fun key(code: Int, down: Boolean): Boolean {
        val voice = code == KeyEvent.KEYCODE_SEARCH || code == KeyEvent.KEYCODE_ASSIST || code == KeyEvent.KEYCODE_VOICE_ASSIST
        val phone = code in CALL_KEYS && call != null
        if (!voice && !phone && code !in MEDIA_KEYS) return false
        if (down) {
            if (pressed.add(code)) when {
                voice -> assistant()
                phone -> call.invoke(code)
                else -> media(code)
            }
        } else pressed.remove(code)
        return true
    }

    fun cancel() = pressed.clear()

    fun backgroundInput(report: Proto) {
        report.bytes(4)?.let { encoded ->
            Proto(encoded).messages(1).forEach { event ->
                val code = event.number(1).toInt()
                if (code in MEDIA_KEYS || code in CALL_KEYS) key(code, event.number(2) != 0L)
            }
        }
    }

    companion object {
        val CALL_KEYS = setOf(KeyEvent.KEYCODE_CALL, KeyEvent.KEYCODE_ENDCALL, KeyEvent.KEYCODE_HEADSETHOOK)
        val MEDIA_KEYS = setOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
    }
}
