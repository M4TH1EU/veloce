package ch.broillet.veloce

import android.app.Application
import ch.broillet.veloce.media.ActiveMedia
import ch.broillet.veloce.connection.Connections
import ch.broillet.veloce.audio.LocalAudioState
import ch.broillet.veloce.connection.WirelessAuto
import ch.broillet.veloce.notifications.CarNotifications
import ch.broillet.veloce.lyrics.LyricsRepository
import ch.broillet.veloce.settings.SettingsStore
import ch.broillet.veloce.calls.PhoneCalls
import ch.broillet.veloce.calls.CarCalls

class VeloceApplication : Application() {
    val settings by lazy { SettingsStore(this) }
    val media by lazy { ActiveMedia(this) }
    val notifications by lazy { CarNotifications(this) { kind -> kind in settings.state.value.noticeKinds } }
    val connections by lazy { Connections(this) }
    val wirelessAuto by lazy { WirelessAuto(this, connections) }
    val lyrics by lazy { LyricsRepository(this) }
    internal val calls by lazy { PhoneCalls(this) }
    internal val carCalls by lazy { CarCalls(this, calls, connections::log) }
    internal val places by lazy { ch.broillet.veloce.hosting.SavedPlaces(this) }
    internal val weather by lazy { ch.broillet.veloce.overview.Weather(this) }
    internal val wallpaper by lazy { ch.broillet.veloce.settings.CarWallpaper(this) }
    internal val passengerInput = kotlinx.coroutines.flow.MutableStateFlow<ch.broillet.veloce.ui.PassengerInput?>(null)

    override fun onCreate() {
        super.onCreate()
        LocalAudioState.recover(this, connections::log)
        wirelessAuto.restore()
    }
}
