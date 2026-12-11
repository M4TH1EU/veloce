# Call support

## Setup

In Veloce's phone settings, open **Phone calls and contacts** to grant phone and
contacts permissions. Enable **Notification & media access** for caller details
and controls from the phone app and VoIP apps. Android's notification-listener
settings must allow the calling app's notifications. Pair with the car and enable
Bluetooth calls to use its microphone and speakers. On dual-SIM phones, configure
a preferred calling SIM; Android may otherwise require account selection on the phone.

The car launcher and sidebar contain a **Phone** entry. Contacts, Favorites, and
Keypad share the top bar. Contacts are grouped using Android's locale-aware alphabetic
index; **A–Z** opens a large letter picker that jumps to a section. All contact numbers
are available, with separate rows for multiple numbers. Contacts and the adaptive
dial pad both ask for confirmation before placing a carrier call.

Calls open in a full-screen view with the available answer/decline/end controls.
Back, minimize, or switching to another app reduces the call to the bottom pill,
temporarily replacing the music pill. Tap it to expand, or use its quick call controls
without leaving the current app. Map controls reserve room for the pill, including
split view. A duration is shown when the calling app supplies a call chronometer.

## Android integration

- `TelecomManager.placeCall` places carrier calls with `CALL_PHONE` permission.
- During projection/preview, `TelephonyCallback.CallStateListener` observes the active
  SIMs with `READ_PHONE_STATE`. A generic carrier-call card is available even without
  notification access. Its off-hook state includes dialing; it supplies no connected
  duration or caller identity.
- Notification-listener access supplies `Notification.CallStyle` caller information,
  phase, and answer/decline/hang-up `PendingIntent`s. Other published call actions
  retain their original labels, without language-dependent action guessing.
- With `ANSWER_PHONE_CALLS`, the public, deprecated `TelecomManager.acceptRingingCall`
  and `endCall` APIs provide carrier-call fallback controls. A call-waiting rejection
  is only offered through an app-specific action, since `endCall` could end the active
  call instead. App-specific actions are preferred when available.
- Notification removal or loss of listener access clears its stored call information
  and actions. Authentication-required actions need the phone unlocked. Contact/call
  contents stay in memory and are excluded from connection diagnostics.

## WhatsApp and other VoIP apps

**Answering from the car is possible when the app publishes an actionable call
notification.** Veloce forwards the same `PendingIntent` used by that notification.
This supports standard CallStyle actions and older app-labeled call buttons. The
calling app remains responsible for answering and updating its notification.

Compatibility must be verified with the installed WhatsApp version and phone.
An app can omit actions, require unlocking, or require its own phone UI. Veloce
cannot force controls in those cases. Android's carrier-call fallback APIs do not
grant control over another app's self-managed VoIP calls.

Contact dialing currently starts carrier calls; initiating WhatsApp calls is not
implemented. The keypad places new calls and does not send in-call DTMF. Additional
controls such as hold, audio-route selection, or mute appear only if the calling app
publishes corresponding notification actions. Veloce forwards call notifications and
controls, while audio stays on Android's normal call/Bluetooth path. Playback
capture cannot capture voice-call audio or supply a car microphone over USB/Wi-Fi.

## References

- [CallStyle notifications and cross-app PendingIntent actions](https://developer.android.com/develop/ui/views/notifications/call-style)
- [TelecomManager: placing calls, answering, and ending calls](https://developer.android.com/reference/android/telecom/TelecomManager)
- [Telephony call-state callbacks](https://developer.android.com/reference/android/telephony/TelephonyCallback.CallStateListener)
- [Contacts Provider retrieval](https://developer.android.com/identity/providers/contacts-provider/retrieve-names)
- [Locale-aware contact indexing](https://developer.android.com/reference/android/icu/text/AlphabeticIndex)
- [Playback capture restrictions](https://developer.android.com/media/platform/av-capture)
