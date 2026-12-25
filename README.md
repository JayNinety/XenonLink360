# XenonLink360

Xbox 360 audio streaming to Android over a local network.

## Components
- `android/` — Android receiver application.
- `xbox360/xenonlink360/` — Xbox 360 audio sender.
- `docs/` — Documentation.
- `protocol/` — Audio transport protocol.

## Audio format
- TCP port: 36000
- Sample rate: 48,000 Hz
- Channels: Stereo
- Format: PCM S16LE
- Block size: 256 frames

## XeUnshackle Integration

XenonLink360 is designed to run as a plugin through **XeUnshackle** on the Xbox 360.

To load it automatically, add the following entry to your `launch.ini`:

```ini
[Plugins]
plugin1 = Hdd:\Apps\XenonLink360\XenonLink360.xex
```

Xenon Forge is an external build dependency and is not included.
See `docs/BUILDING.md`.
