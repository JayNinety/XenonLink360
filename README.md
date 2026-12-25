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

Xenon Forge is an external build dependency and is not included.
See `docs/BUILDING.md`.
