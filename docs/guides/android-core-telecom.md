# Android: Jetpack Core-Telecom

_Experimental. Android 8 and later, self-managed mode only._

[Core-Telecom](https://developer.android.com/develop/connectivity/telecom/voip-app/telecom) (`androidx.core:core-telecom`) is Google's Jetpack library for VoIP calls. In self-managed mode, CallKeep can run calls through it instead of its own `ConnectionService`:

- On Android 14 and later, it uses the platform's call API (`CallControl`): Telecom accepts or refuses each change (answer, hold, end, audio route) and says why.
- On Android 13 and earlier, it uses a `ConnectionService` of its own, maintained by Google.
- Telecom handles the call for the other surfaces: Bluetooth headsets, watches, Android Auto.

`ConnectionService` isn't deprecated: CallKeep's own implementation stays the default, and the only one for managed mode, where Android shows its call screen. Core-Telecom is self-managed only: your app shows its own call screen, as in [self-managed mode](android-self-managed.md).

## Enable it

1. Add the library to your app, in `android/gradle.properties`:

   ```properties
   callkeepCoreTelecom=true
   ```

   CallKeep then compiles its Core-Telecom backend, in Kotlin, and depends on `androidx.core:core-telecom` (set `callkeepCoreTelecomVersion` to choose another version than 1.1.0). The library's manifest adds a `ConnectionService`, a broadcast receiver and the `MANAGE_OWN_CALLS`, `BLUETOOTH_CONNECT` and `MODIFY_AUDIO_SETTINGS` permissions to your app. Your app needs a `minSdkVersion` of 24 or more, and the Kotlin Gradle plugin, as React Native apps have.

2. Turn it on in the `android` options of `setup()`, with `selfManaged`:

   ```js
   RNCallKeep.setup({
     android: {
       selfManaged: true,
       coreTelecom: true,
       // ...
     },
   });
   ```

Without `callkeepCoreTelecom=true`, as when a JavaScript update sets `coreTelecom: true` before a new build of the app, CallKeep logs an error and the calls go through its `ConnectionService`. CallKeep's ProGuard rules keep the backend in apps that shrink their code.

## What changes

JavaScript gets the same events, and calls the same methods, with these differences:

| | CallKeep's ConnectionService | Core-Telecom |
| --- | --- | --- |
| `showIncomingCallUi` | when Telecom asks for it | right after `didDisplayIncomingCall` |
| `setAudioRoute()` | resolves `true`, even without the route | resolves `true` once Telecom has switched, rejects when the call has no such route or Telecom refuses |
| `getAudioRoutes()` | the devices `AudioManager` lists | during a call, the call's routes from Telecom |
| `sendDTMF()`, `updateDisplay()` | supported | ignored, with a warning: a call keeps the name and number it was added with |
| `setConnectionState()` | every state | `STATE_ACTIVE` and `STATE_HOLDING` only |
| `foregroundService` option | CallKeep's service runs during calls | not used: see below |

Two calls can't be set up with Telecom at the same time: CallKeep adds them one after the other.

## Notifications and the background

Core-Telecom gives your app foreground priority during a call as long as it posts a [`CallStyle`](https://developer.android.com/reference/android/app/Notification.CallStyle) notification within 5 seconds of the call's start. Your app posts it, for incoming calls when it gets `showIncomingCallUi`, and for outgoing calls when it starts them. Without it, Android may stop your app in the background.

## Testing Core-Telecom's ConnectionService

`coreTelecomBackwardsCompatSdkLevel` sets the highest Android SDK level on which Core-Telecom uses its `ConnectionService` (default 33). Set it to the device's level to try that code path on a recent device.

The [example app](../../example/) builds with `callkeepCoreTelecom=true`: its "Jetpack Core-Telecom" switch turns `coreTelecom` on.
