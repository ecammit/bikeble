# Capturing BLE traffic

Verified captures are the most valuable contribution to this project ([10](../protocol/10-open-questions.md)).

## From the library (easiest)

```kotlin
val bike = BikeComputer(id, transport, store, BikeConfig(captureRawFrames = true))
bike.events.filterIsInstance<BikeEvent.RawFrame>().collect {
    println("${it.timestampMillis} ${it.direction} …${it.characteristic.substring(4, 8)} ${it.bytes.toHex()}")
}
```

`SENT` frames are the 20-byte writes (including each alert chunk); `RECEIVED` frames are individual
notifications, so a sync envelope appears as ten 20-byte `…26` lines. Save the log with a note of what you did.

## Android system log

*Developer options → Enable Bluetooth HCI snoop log*, reproduce, then `adb bugreport` and open
`btsnoop_hci.log` in Wireshark (filter `btatt`). This also shows the pairing exchange, which the library cannot.

## Dedicated tools

* **nRF Connect** (Android/iOS): connect, enable notifications, write test frames by hand.
* **nRF Sniffer + Wireshark** (needs an nRF52 dongle): captures over the air, including pairing.
* **Apple PacketLogger** (Additional Tools for Xcode) with the Bluetooth logging profile on an iPhone.

## What to record, for each finding

Device brand and hardware generation (the advertised `CD1x` UUID), firmware version shown on the device, and
the action you took. For measured values, also note the *ground truth* (route distance, GPS position,
speed). Redact nothing protocol-related, but do remove your own GPS positions if they are sensitive.
