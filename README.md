# FitBuzz

FitBuzz is an Android app that makes a Google Fitbit Air vibrate while the phone rings, and when an app that you choose shows a new notification.

<img src="screenshots/start.png" alt="The start page of FitBuzz with the Calls tab" width="300"> <img src="screenshots/quiet.png" alt="The Quiet tab of FitBuzz with the silent time" width="300">

FitBuzz is not made by Google or Fitbit. It uses an unofficial protocol, so a firmware update of the band can stop it.

## How it works

The Fitbit Air has no command for a vibration. It vibrates one time when its vibration strength changes. FitBuzz writes the other strength and then the current strength in one message. The band vibrates and keeps its strength.

FitBuzz shares the band with the Google Health app. For each ring, FitBuzz does these steps:

1. Connect to the paired band over Bluetooth LE.
2. Wait until the traffic of Google Health on the tracker channel is quiet.
3. Open a secure session with Golden Gate, the open-source network stack of Fitbit.
4. Send one message for each vibration, in the rhythm of the chosen pattern, until the call stops, for 45 seconds at most. If you set a buzz count for calls, FitBuzz stops after that number of vibrations.
5. Give the channel back to Google Health and disconnect.

The call state comes from the telephony service of Android (idle, ringing, in a call). In the default mode, every call makes the band vibrate and FitBuzz does not read the number.

In the mode "Only calls from chosen contacts", FitBuzz reads the number of the incoming call and compares it with the numbers that you chose. Android gives the number only to apps with the Call logs permission. A call from a different number, or a call without a number, does not make the band vibrate. FitBuzz keeps the name and the number of each chosen contact on the phone. It does not read your other contacts.

Calls in WhatsApp do not change the call state of Android. If "Buzz on WhatsApp calls" is on, FitBuzz finds an incoming voice or video call by the call notification of WhatsApp. The band stops when that notification goes away or shows an answered call. On Android 12 and later, FitBuzz also reads the audio mode of the phone (ringtone, call or normal), so the band stops when you answer. Calls in other apps do not make the band vibrate.

For app notifications, FitBuzz uses a notification listener. This is an Android service that sees the notifications of all apps after you allow notification access. FitBuzz reads which app posted the notification. It does not store the text. A new notification from a chosen app gives the number of vibrations that you set as "Buzz count" (1 to 10, 2 by default). These notifications do not vibrate the band:

- Notifications that the phone shows without sound, for example a muted chat.
- Permanent notifications, for example a call screen, a download, or music.
- Updates of a notification that has the same text.
- More notifications from the same app in the next 10 seconds.
- All app notifications while the screen is on and the phone is unlocked, if "Not while I use the phone" is on.
- Notifications that go away in the wait time, if "Wait before buzz" is on.

| Path | Contents |
|---|---|
| `fitbitair/` | The Golden Gate bindings, the native libraries and the protocol helpers from the fitbit-air library. `AirClient.kt` is the band driver. |
| `app/.../PhoneCalls.kt` | The call state for each SIM. |
| `app/.../CallService.kt` | The foreground service that listens for calls, and the receiver that starts it after a restart of the phone. |
| `app/.../AppNotifications.kt` | The notification listener for the apps that you choose. |
| `app/.../Buzzer.kt` | The ring logic: start, stop, and a new try after a failure. |
| `app/.../MainActivity.kt` | The screen: permissions, the switch, the test button, and the log. |

## Languages

The screen and the notification of the call listener are in English and in German. FitBuzz uses the language of the phone. The Log tab is in English in each language.

The names of the switches in this file are the English names.

## Build and install

You need the Android SDK with platform 36, and JDK 17 or later.

1. Write the path of the Android SDK into `local.properties`: `sdk.dir=/path/to/android-sdk`.
2. Connect the phone with USB debugging on.
3. Run these commands in the project folder:

```
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Set up on the phone

Before you start, pair the Fitbit Air in the Google Health app.

1. Open FitBuzz.
2. Tap "Allow permissions" and allow Phone, Nearby devices and Notifications.
3. Make sure that the first card shows "Paired: Google Fitbit Air".
4. Tap "Test buzz". The band vibrates three times.
5. Set "Buzz on incoming calls" to on. A permanent notification shows that FitBuzz listens.
6. Tap "Battery settings" and set FitBuzz to "Unrestricted". If you do not, Android can stop the listener in the background.

## Set up app notifications

1. Open FitBuzz and tap "Choose apps".
2. Tick each app, for example WhatsApp, and tap "Done".
3. Tap "Allow notification access" and set FitBuzz to on in the list that Android shows.

## Set up WhatsApp calls

1. Open FitBuzz and set "Buzz on WhatsApp calls" on the "Calls" tab to on.
2. If the button "Allow notification access" shows, tap it and set FitBuzz to on in the list that Android shows.

The configuration for calls also applies to WhatsApp calls, with these differences:

- WhatsApp does not give the number of the caller. If "Only calls from chosen contacts" is on, FitBuzz compares the name in the notification with the names of the chosen contacts.
- "Ignore for VIP contacts" does not apply. In the silent time, no WhatsApp call vibrates the band.

## Silent between

If "Silent between" is on, calls and app notifications do not vibrate the band from the start time to the end time. The default is 23:00 to 08:00. If the end time is before the start time, the end is on the next day. "Test buzz" always vibrates the band.

If "Ignore for VIP contacts" is on, a call from a starred contact vibrates the band in the silent time too. A starred contact is a contact that you marked as a favorite in the contacts app of the phone. This switch needs the Contacts permission and the Call logs permission. It applies to calls only, not to app notifications.

## Not while I use the phone

If "Not while I use the phone" is on, calls and app notifications do not vibrate the band while the screen is on and the phone is unlocked. A locked phone does not count as in use, also when a call turns its screen on.

If the phone has no lock screen, an incoming call turns the screen on and the phone then counts as in use. With this switch on, calls do not vibrate the band on such a phone.

## Wait before buzz

If "Wait before buzz" is set to a time, an app notification waits that time before it vibrates the band. The time is 1 to 10 seconds, and "Off" is the default. If the notification goes away in the wait, the band does not vibrate.

Use this if you read messages on a computer, for example with WhatsApp Web. WhatsApp removes the notification on the phone a moment after you read the message on the computer. A message in a chat that is not open on the computer still vibrates the band. Calls do not wait.

## Not in the car

If "Not in the car" is on, calls and app notifications do not vibrate the band while the phone is connected to Android Auto. The screen of the car shows the call or the notification in that time. "Test buzz" always vibrates the band.

The Android Auto app reports the connection to FitBuzz. A Bluetooth connection to a car without Android Auto does not count.

## Set up chosen contacts

1. Open FitBuzz and set "Only calls from chosen contacts" to on.
2. Allow the Call logs permission when Android asks.
3. Tap "Add contact" and tap a phone number in the contact list of Android.
4. If a contact has more than one number, add each number.

## Buzz count and vibration pattern

"Buzz count" on the "Buzz" tab is the number of vibrations for an app notification and for "Test buzz".

A call has its own configuration on the "Calls" tab. If "Buzz until the call is answered" is on, a call vibrates until it stops, for 45 seconds at most. This is the default. If the switch is off, a call vibrates the number of times that you set as "Buzz count" on that tab (1 to 10, 2 by default).

"Vibration pattern" is the rhythm. It applies to calls, app notifications and "Test buzz":

| Pattern | Time between vibrations |
|---|---|
| Steady | 1 second |
| Fast | 0.5 seconds |
| Rapid | 0.25 seconds |
| Slow | 2 seconds |
| Pairs | 0.45 seconds, then 1.5 seconds |
| Triples | 0.45 seconds two times, then 1.5 seconds |

The time counts from one message to the next. FitBuzz sends a message only after the band answered the message before it. If the answer takes longer than the time of the pattern, the next vibration comes when the answer arrives.

The band cannot change the length of one vibration. It has two strengths, and FitBuzz uses the strength that you set in Google Health.

## Known limits

- The first vibration comes approximately 3 to 4 seconds after the phone starts to ring. FitBuzz makes a new connection for each call. If Google Health syncs at that moment, the delay is longer.
- After a ring, Google Health can show for a short time that it cannot sync alarms or band settings. A sync in Google Health corrects this.
- If the band does not answer, FitBuzz tries again 1.5 seconds later, four times at most for each call.
- Sometimes Android shows the band as connected, but the band sends nothing. FitBuzz then stops after 3 seconds and closes the link. The next try waits 2.5 to 10 seconds, until Android reports that the link is closed.
- While the Google Health app is open on the screen, it uses the band all the time. A ring can then fail with `AIR_NO_REPLY`. "Test buzz" does not try again.

## Test results

The test phone was a Pixel 11 Pro with Android 17 and a Google Fitbit Air (29 November 2026).

- "Test buzz" vibrated the band three times. The first vibration came 3.5 seconds after the tap.
- One "Test buzz" failed with `AIR_NO_REPLY` at the time when the Google Health app was opened.
- A test notification from a chosen app vibrated the band two times. The first vibration came 0.8 seconds after the notification.
- The mode "Only calls from chosen contacts" is not tested with a real call yet.
- "Buzz on WhatsApp calls" is not tested with a real call yet.
- The call listener started as a foreground service. A real incoming call is not tested yet.

## Third-party libraries

FitBuzz includes code and binaries from these projects. It includes no code and no binary from the Google Health app or the Fitbit app.

| Library | Use | License |
|---|---|---|
| [fitbit-air](https://github.com/ThoreKoritzius/fitbit-air) by Thore Koritzius | The protocol steps, the helper classes and the built native libraries. `AirClient.kt` and `PhoneCalls.kt` are adapted from it. | MIT |
| [Golden Gate](https://github.com/Google-Health-API/golden-gate) by Fitbit, Inc. | The network stack for the secure session (`libgg.so`, `libxp.so`, and the Kotlin bindings). | Apache-2.0 |
| [Mbed TLS](https://github.com/Mbed-TLS/mbedtls) 2.28.10 | The encryption inside `libgg.so`. | Apache-2.0 |
| [lwIP](https://savannah.nongnu.org/projects/lwip/) | The IP layer inside `libgg.so`. | BSD 3-Clause |
| [RxJava](https://github.com/ReactiveX/RxJava) 2.2.21 and [RxAndroid](https://github.com/ReactiveX/RxAndroid) 2.1.1 | Used by the Golden Gate bindings. | Apache-2.0 |
| [OkHttp](https://github.com/square/okhttp) 4.12.0 | Used by the Golden Gate bindings. | Apache-2.0 |
| [Timber](https://github.com/JakeWharton/timber) 4.7.1 | Used by the Golden Gate bindings. | Apache-2.0 |
| [AndroidX](https://developer.android.com/jetpack/androidx) and [Jetpack Compose](https://developer.android.com/compose) | The screen. | Apache-2.0 |

[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) has the commits, the copyright lines and the list of copied and adapted files. The full license texts are in the [licenses](licenses/) folder.
