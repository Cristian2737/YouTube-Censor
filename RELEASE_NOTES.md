# YouTube Censor 0.11.0 - caption timing alpha

Already using YouTube Censor? Refresh the source in Morphe Manager, select version 0.11.0 and repatch a clean supported YouTube APK with your usual patches and signing key. If this release is hidden, enable pre-release patches for this source.

[Add YouTube Censor to Morphe](https://morphe.software/add-source?github=Cristian2737/YouTube-Censor&name=YouTube%20Censor&app=com.google.android.youtube) · [Installation guide](https://github.com/Cristian2737/YouTube-Censor#install-on-android)

## What's changed

- Spaces, punctuation and speaker arrows no longer delay the start of a timed word. Consecutive formatting fragments share the next usable timestamp.
- Playback checks follow the player clock and speed. They run more frequently near a mute or restore and less often when the next match is far away.
- Automatic captions get limited protection against early and late timestamps. Separate mute intervals leave clean gaps audible.
- Sparse or duplicate timestamps can no longer prevent the filter from looking for richer word timing on long videos.

## Recommended settings

In **Settings > Morphe > Player > YouTube Censor > Mute timing**, enable **Fetch word timing on this device** and start with **Mute before word** at 150 ms. The filter can add up to 40 ms of lead and up to 80 ms of tail on automatically timed words. Reduce the buffer if adjacent speech is clipped. Set it to zero for the original word timestamps.

The revised timing was checked with long-form captions, offline audio samples and simulated playback at five speeds. This release has not had a new phone listening test. Missing or inaccurate captions and audio output latency can still cause missed words or clipped speech. Playback requires no speech recognition model on the phone.

## Files

- **youtube-censor.mpp** is the Morphe patch bundle. For manual import, choose **Sources > + > Local**.
- **youtube-censor-corresponding-source.tar.gz** includes the applied upstream and overlay source, scripts and tests.
- **SHA256SUMS**, **LICENSE** and **NOTICE** accompany the release.
