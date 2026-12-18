# YouTube Censor

## 0.14.0 · Match creator captions to spoken word times

- Start using the automatic caption timing as soon as it arrives. Check a second track in the same language when the creator supplied one. A failed second request leaves the first track in use.
- Align nearby phrases to compensate for timing differences between the two tracks. Recover a missed word only when the automatic track supplies an individual time slot. Reject ambiguous repeats, insertions and unsupported substitutions.
- Keep the existing audio timing for videos with only automatic captions. Diagnostics report how many additional mutes came from paired captions.
- Import one .mpp in Morphe Manager and repatch a clean supported YouTube APK. Keep your package name and signing key. This version was tested with YouTube 21.30.216.

## 0.13.3 · Match mutes to audio samples

- Allow up to five seconds on cold launch for caption timing before the player queues its first audio packet. Limit very short words followed by sound annotations to the start of the next spoken word.
- Use the media sink’s timestamp on matching PCM16 output buffers. Preserve source bytes, short writes and errors.
- Estimate caption lag from the surrounding speech. Move both ends together to avoid lengthening the mute.
- Retain the volume fallback for unsupported outputs. The filter still requires word timing. It cannot isolate two simultaneous voices.
