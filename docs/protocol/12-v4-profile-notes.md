# 12 · V4 ("S605") profile: notes, and why it is not supported

> **Status: Inferred from the official SpeedX app v3.0.0 (decompiled). Never tried on hardware. Not implemented.**

The fifth hardware generation advertises service data `0000CD14` and talks a different GATT profile, the
`605ACDxx-A473-4EA1-B985-38F488DE94DC` family listed in [01](01-gatt-profile.md#the-v2-profile-that-was-never-used). The
official app drives it with a separate class (`S605CentralInvocation`). The frame version byte is `02`; the CRC-8 is the same
function as for V0–V3.

## Why this library does not implement it

The official handshake for this unit pushes the user's data to the device so that it can reach the vendor's cloud:

| Step | What is sent |
|---|---|
| session token, three 16-byte chunks | the user's vendor-cloud login token |
| user information | vendor account id, sex, birthday, height, weight, training target |
| Wi-Fi password | the user's Wi-Fi password, on request from the device |

A third-party client has no use for any of these (the cloud service is gone), and the library should never ask for or
forward such data. Whether the unit works at all without them is unknown, so V4 stays unsupported until someone with the
hardware says otherwise. `DeviceIdentity.isSupported` stays `false` for V4.

## What is known (for anyone who wants to try)

| Item | Detail |
|---|---|
| Characteristics | `…51` request write, `…50` configuration write (the same UUID as the service), `…53` transfer write, `…52` response notify, `…54` and `…55` notify |
| Device info | locale, mileage unit, hardware type, brand, wheel, notifications allowed, vibrate-to-wake. No battery, firmware, back light or tail-light |
| Settings | opcodes 5 vibrate-to-wake, 6 wheel, 7 language, 8 mileage unit, 9 notifications, 10 device name (three chunks), 11 system time |
| System time | ten ASCII digits of UTC epoch seconds plus a 1-based index into a list of IANA zone names, not BCD local time |
| Routes | the same 512-byte header and 200-byte packet sequence as [13](13-route-upload.md), over `…51`, `…52` and `…53`, 1000 points at most |
| Ride sync | none over Bluetooth in the official code (the unit uploads over Wi-Fi) |

The write type used for the request characteristic is not set by the official app, so a client may need write-with-response
there.
