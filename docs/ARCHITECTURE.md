# Architecture

1. Xbox captures audio and prepares stereo PCM.
2. The sender transmits PCM over TCP.
3. Android receives and buffers the stream.
4. Android plays the audio through its audio playback system.

The Android foreground service supports background playback
and notification controls.
