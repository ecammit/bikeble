package org.bikeble

/**
 * Golden byte vectors. They were produced by an independent Python port of the ORIGINAL Java app's
 * checksum and frame-building code (32-bit int semantics included), so they pin the new implementation
 * to the behaviour of the shipped app. The same values appear in docs/protocol/appendix-test-vectors.md.
 */
object GoldenVectors {
    const val requestDeviceInfo: String = "010100000000000000000000000000000000002a"
    const val requestSummaries: String = "0105241031130509000000000000000000000068"
    const val requestData: String = "0106241031130509000000000000000000000016"
    const val requestDataBinaryMonth: String = "0106240a31130509000000000000000000000022"
    const val requestDataMay: String = "01062505020708090000000000000000000000d8"
    const val ackSaved: String = "010b0102020100000000000000000000000000ab"
    const val ackNotSavedPreview: String = "010b020100000000000000000000000000000037"
    const val clientHello: String = "010c305978613857787021580000000000000083"
    const val alertRequest: String = "010d0000000000000000000000000000000000d5"
    const val setTimeWest: String = "010124103113050914000000000000000000004b"
    const val setTimeEast: String = "01012501020304050a000000000000000000002a"
    const val setVibrate: String = "010201000000000000000000000000000000005a"
    const val setWheel: String = "01038a0000000000000000000000000000000007"
    const val setLanguage: String = "01060100000000000000000000000000000000f2"
    const val setTaillight: String = "01070200000000000000000000000000000000ca"
    const val setDeviceName: String = "010a506978656c203900000000000000000000c7"
    const val setDistanceUnit: String = "010c0100000000000000000000000000000000f1"
    const val setDeviceNameEuro: String = "010a6162e282ace282ace282ace282ac0000008e"
    const val deviceInfo: String = "01010102033201504d0201010101028a015a0148"
    const val battery: String = "0104430100000000000000000000000000000031"
    const val syncDoneOk: String = "010801002f00000000000000000000000000002a"
    const val syncDoneNotFound: String = "010801110000000000000000000000000000007b"
    const val alertEnvelope: String = "0101416c696365000000000000000000000048656c6c6f207468657265000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000002245"
    const val summaryEnvelope: String = "0101010004002410311305092410311200000a0039300000450f00005700050087010000ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff00007e26"
    const val sampleEnvelope: String = "010203000100241031120010004236114580710570837b001219dc0500003c507896f0d1030024103112002000000000000000000000000000000000000000000000fbe8ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff0100ac2e"
    const val sample1: String = "0100241031120010004236114580710570837b001219dc0500003c507896f0d1"
    const val sample2: String = "030024103112002000000000000000000000000000000000000000000000fbe8"

    /** Frame hex to the CRC-8 byte the original `Utils.crc8Calc` produced. */
    val crc8Cases: List<Pair<String, Int>> = listOf(
        "014dca182530bb1d6d132cded6237b2ed91e3f72" to 0x62,
        "01cb1971174494d6493c9d5c3460be31201e69fe" to 0x20,
        "01a0eee8b9997f5c7c2999fdafe593253cd654af" to 0xDF,
        "01fad71427a0aeb3fee9232f8af2211f9ee491c5" to 0xFB,
        "010becb5563bfc1e6f93427ecbc8fe2955e5cd8e" to 0x9A,
        "01dc8ed4b7c2764d2a5a4d767706f85d8690024a" to 0x4A,
        "01ffffffffffffffffffffffffffffffffffffff" to 0xB2,
        "0100000000000000000000000000000000000000" to 0x00,
    )

    /** 200-byte buffer hex to the CRC-16 the original `Utils.crc16Calc` produced. */
    val crc16Cases: List<Pair<String, Int>> = listOf(
        "01bda3401be9c8cbccc935f6cd1f61226ae15338ae1a34004d33ba0d246ac04c81b1baf23e3bf9eef5f79f2b4934af87f5520b69b94b0d982e85bb55b672a872637acd7466fcb60e0e8ff18463b0e4b2ba29703474f064ac68f700f5b02b3dc666f45bdeaa2ccaedcd2b5157410e4dee4af2b34f430a073447de636c0e806c957ba684d6431fb5ead7424d09e15d024c5848f23d1fa6f7361d7f618d1532e70e20e2a6668de7f47e8467e546d53ec8e2a1257bdb256c9b3e4fbb498146ef7030cbf9537252dccead" to 0x2285,
        "0164b6a32fbb09adeae109c4a997203975352b878b145c8a42d884cf4cfda72d8e1d5dd92589082d852a7122873ee805add58942167a385286195c679f9c6994e45b8ab1098012070961f37de436ddfdc99d6e75af6547cfb11b42072482dc531c2bc3907c9617eb5e5089e40186baa8a57d119e6fb65d00abc32af38e667f022e872d49cc15c90b999b772b4fc7a6fd4c914a16db4708752b0f1544b835c0e719097dfa8701e9232f21f2812687786976ebfcc327f5931765274ba9829b4406f61ff889326ffa94" to 0xA259,
        "01edeeee3c669f2bf20894ea27e689c66b6b262e4886b8438f39ba76fef8c90c5101fbe6cf9a48d5b0c0a13da900a6adcb3d64069481be21c9c727b8db8c188f341a924c7f88dfa161bfdb0ecc682919d2e64692f8194157f1d4af90988285cf7a9af7c93d5552266afe70e7aae6da47627c2e59af2ea37abc84670ad3c4d36bc08aad1fff8eb8406e2f8a7fc4cce4dd9f0b4110d9f2fa0025c8efe57f37724f4d37ea2b14004077139b4180df3932249962c6857200059aeb8ea17cf3787e0ed29d1c0b63ffd729" to 0xA802,
        "0174d9bd74fc11add7b9ca6503952269fd669f6376ee71879737fd5f72f8d51c4ac91b6d0c48d41a1e5ec9e6a0392854a8615eef109fc1bfa9e2563701288f29b3d73f6ac2b69edd2c19f264bee462a5baf20fd27ecf14c011ed201f836320adb98bab1686a28d9801210c7736f3eec580dcfc43fe5d049b4d78a7a3ebb92865c8517ed02111f6a652da3524872b6a31d7ffe4587744d5eb783e96968f89be828565e07e5f7d784e9060a721ca807d7633ed123402f376e5bf1496773d19616326be5be5850336b3" to 0x6B61,
    )

    // --- Frames captured from a real device (a "Leopard Pro", hardware V1). Contain no location data. ---

    /** Device-info response: firmware 1.0.15 (BCD bytes 01 00 15), English, miles, hardware V1, brand Leopard Pro, wheel 0xC3. */
    const val realDeviceInfo: String = "010101001501011e00010101010103c301050150"
    const val realDeviceInfoCharging9Percent: String = "010101001501011e09010101010103c3010501b7"

    /** Sensor frame: battery 9 %, charging. */
    const val realBattery: String = "01040901000000000000000000000000000000d4"

    /** Sync-finished frame after a ride download: kind 1, result 0 (success), 47 envelopes sent. */
    const val realSyncFinished: String = "010801002f00000000000000000000000000002a"

    /** Sync-finished frame answering a summary request when the device had nothing new: kind 1, result 2, 0 envelopes. */
    const val realNothingNew: String = "010801020000000000000000000000000000005d"

    /** A summary fragment of a real ride (46 min elapsed, 2496 s timer, 19438 distance, 279 samples), trailer included. */
    const val realSummaryFragment: String = "04002603161840102603161754080a00ee4b0000c0090000370000001701d8b6"
}
