# Privacy

On supported players this version processes decoded playback audio in memory. It measures brief changes in sound level and uses a scratch buffer to silence matching samples. The patch does not use the microphone, write audio files or upload samples. The Android log can show a numeric playback-path status without video IDs or dialogue.

YouTube Censor matches words and computes mute intervals on the Android device. It makes direct HTTPS requests to YouTube for a public watch page, caption track metadata and timed captions; YouTube receives ordinary request metadata such as your network address. It does not send audio, your word list or your channel rules to an external analysis service. No AI model, analytics SDK, paid API or project-operated relay is added.

When both tracks are available, the on-device timing option can request one additional same-language caption track from YouTube. The comparison keeps temporary word lists in memory for the current video and drops them on a video change. The schedule cache retains timing data.

The runtime uses bounded in-process caption/configuration caches and an acquisition worker. Existing YouTube networking, login behavior and other installed patches are outside this patch's control. Optional diagnostics are intended for troubleshooting, not telemetry. Review issue attachments before posting: do not include account cookies/tokens, signing keys, complete UI dumps or raw caption URLs with session parameters.

A private build may include a local cue sheet of video IDs and numeric times. This data stays on the device. Keep that bundle private if the video list is sensitive.
