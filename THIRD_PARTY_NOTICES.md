# Third-party notices

FitBuzz includes no code and no binary from the Google Health app or the Fitbit app.

## fitbit-air

- Source: https://github.com/ThoreKoritzius/fitbit-air, commit `f1e878ce60e419c049b83e45ef47df71329d0b44`
- The native libraries, `AirSessionCallbacks.kt` and `AirBluetoothService.kt` come from the later commit `668dba911bdbc52e1f0743935fc9130416ef0ad4`.
- Four files of the Golden Gate bindings come from the later commit `1bb9eca21c1920ffe5bcbfc683ee0cbdfb7360c3`: `SingleCoapResponseListener.kt`, `BlockwiseCoapResponseListener.kt`, `BaseOutgoingMessageBuilder.kt` and `ResourceHandlerInvoker.kt`.
- Copyright (c) 2026 Thore Koritzius
- License: MIT, see `licenses/fitbit-air-MIT.txt`

These files are copies without changes: `fitbitair/src/main/kotlin/dev/airpulse/fitbit_air/*.kt` and `fitbitair/consumer-rules.pro`. The file `AirBluetoothService.kt` is the exception. It holds one object from `AirLinkRelease.kt` of the library, without changes to that object.

These files are adapted from the library:

- `fitbitair/src/main/kotlin/de/miga/fitbuzz/band/AirClient.kt` is a port of the ring operation of `FitbitAirPlugin.kt` without Flutter. It also asks Android for the packet size (MTU) of the link. Its guard against a stopped Bluetooth service is a port from `FitbitAirClient.kt`.
- `app/src/main/kotlin/de/miga/fitbuzz/PhoneCalls.kt` is adapted from `RelayPhoneCalls.kt` of the example app.
- `app/src/main/kotlin/de/miga/fitbuzz/CallAudio.kt` is adapted from `RelayCallAudio.kt` of the example app.
- `fitbitair/src/main/kotlin/de/miga/fitbuzz/band/LinkRelease.kt` and the link recovery in `AirClient.kt` are adapted from `AirLinkRelease.kt`, `AirLinkReset.kt` and `FitbitAirClient.kt`.
- `fitbitair/src/main/kotlin/de/miga/fitbuzz/band/HandshakeDeadline.kt` and its test are adapted from `AirHandshakeDeadline.kt` and `AirHandshakeDeadlineTest.kt` of commit `5eb92a0d0bf9e13813f3b1940c50a7687d411a07`.
- The check for notification access in `app/src/main/kotlin/de/miga/fitbuzz/AppNotifications.kt` is adapted from `CalendarRelayService.kt` of the example app.
- `fitbitair/src/test/kotlin/com/fitbit/goldengate/bindings/coap/CoapResponseListenerErrorTest.kt` is a copy that uses JUnit 4.

## Golden Gate

- Source: https://github.com/Google-Health-API/golden-gate, commit `b8a6f2552e12aaf92c1549dc88a41c9b7e73f1aa`
- Copyright 2017-2020 Fitbit, Inc.
- License: Apache License 2.0, see `licenses/Apache-2.0.txt` and `licenses/golden-gate-NOTICE.txt`

The Kotlin sources in `fitbitair/src/main/kotlin/com/fitbit/goldengate/bindings/` and the native libraries in `fitbitair/src/main/jniLibs/` come from the fitbit-air repository without changes. The fitbit-air project built the native libraries from the public Golden Gate source and adapted the Kotlin bindings.

## Mbed TLS (linked into `libgg.so`)

- Source: https://github.com/Mbed-TLS/mbedtls, release 2.28.10
- License: Apache-2.0, see `licenses/mbedtls-LICENSE.txt`

## lwIP (linked into `libgg.so`)

- Source: https://savannah.nongnu.org/projects/lwip/
- Copyright (c) 2001, 2002 Swedish Institute of Computer Science
- License: BSD 3-Clause, see `licenses/lwip-BSD.txt`
