# Building XenonLink360

## Android

Requirements: Java 17 and Android SDK.

```bash
cd android
./gradlew assembleDebug
```

## Xbox 360

Xenon Forge is not included in this repository.

Clone Xenon Forge separately. Copy `xbox360/xenonlink360/` into
the Xenon Forge checkout at `src/examples/audio_relay/`.

From the Xenon Forge root:

```bash
bin/buck2 build -m ppc64-ilp32 \
    //src/examples/audio_relay:audio_relay \
    --out XenonLink360.xex
```

The official Xenon Forge Git URL and required revision must be
verified and documented before publication.
