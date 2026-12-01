# Contributing

Thanks for helping keep these devices useful. The most valuable contributions are **verified protocol facts**.

## Protocol findings

If you have hardware and a capture, please:

1. Add the capture's frames as a test vector (`bikeble/src/commonTest/.../GoldenVectors.kt`) and to
   `docs/protocol/appendix-test-vectors.md`.
2. Update the confidence tag (Confirmed / Inferred / Unknown) of every field the capture settles, and remove
   the matching item from `docs/protocol/10-open-questions.md`.
3. Describe the device: model, brand, hardware generation (`CD10`–`CD14`), firmware version.

## Code

* `./gradlew :bikeble:jvmTest :bikeble:testAndroidHostTest` must pass; on macOS with Xcode also
  `:bikeble:iosSimulatorArm64Test`. The shared code in `commonMain` must not import `java.*`/`platform.*`.
* Public API is explicit (`explicitApi()`); every public declaration needs KDoc and a stated behaviour on
  failure (exception type, or documented `null`).
* No credentials or personal data in test vectors.

## Licensing

By contributing you agree your work is licensed under Apache-2.0, as is the rest of the project. Do not
copy code or text from the original vendors' apps or SDKs.
