package ch.broillet.veloce.ui

import androidx.annotation.DrawableRes
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import ch.broillet.veloce.R

internal enum class CarSymbol(@param:DrawableRes val icon: Int) {
    Home(R.drawable.ic_rounded_home),
    Navigation(R.drawable.ic_rounded_navigation),
    SplitScreen(R.drawable.ic_rounded_split_screen),
    Fullscreen(R.drawable.ic_rounded_fullscreen),
    Bell(R.drawable.ic_rounded_notifications),
    Phone(R.drawable.ic_rounded_phone),
    CallEnd(R.drawable.ic_rounded_call_end),
    Minimize(R.drawable.ic_rounded_minimize),
    Car(R.drawable.ic_rounded_car),
    Connection(R.drawable.ic_rounded_usb),
    Wireless(R.drawable.ic_rounded_wifi_4),
    Check(R.drawable.ic_rounded_check),
    Back(R.drawable.ic_rounded_back),
    Play(R.drawable.ic_rounded_play),
    Pause(R.drawable.ic_rounded_pause),
    Previous(R.drawable.ic_rounded_previous),
    Next(R.drawable.ic_rounded_next),
    Rewind(R.drawable.ic_rounded_rewind),
    Forward(R.drawable.ic_rounded_forward),
    Close(R.drawable.ic_rounded_close),
    Search(R.drawable.ic_rounded_search),
    Warning(R.drawable.ic_rounded_warning),
    Info(R.drawable.ic_rounded_info),
    Action(R.drawable.ic_rounded_tune),
    Settings(R.drawable.ic_rounded_settings),
    Palette(R.drawable.ic_rounded_palette),
    Shift(R.drawable.ic_rounded_shift),
    Backspace(R.drawable.ic_rounded_backspace),
    Pan(R.drawable.ic_rounded_pan),
    Refresh(R.drawable.ic_rounded_refresh),
    ChevronRight(R.drawable.ic_rounded_chevron_right),
    ScrollUp(R.drawable.ic_rounded_scroll_up),
    ScrollDown(R.drawable.ic_rounded_scroll_down),
    PagePrevious(R.drawable.ic_rounded_page_previous),
    PageNext(R.drawable.ic_rounded_page_next),
    Shuffle(R.drawable.ic_rounded_shuffle),
    Library(R.drawable.ic_rounded_library),
    Queue(R.drawable.ic_rounded_queue),
    More(R.drawable.ic_rounded_more),
    Lyrics(R.drawable.ic_rounded_lyrics),
    Music(R.drawable.ic_rounded_music),
    Veloce(R.drawable.ic_veloce_mark),
}

@Composable
internal fun CarGlyph(symbol: CarSymbol, modifier: Modifier, tint: Color) {
    Icon(painterResource(symbol.icon), contentDescription = null, modifier = modifier, tint = tint)
}
