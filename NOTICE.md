# Diapason — licence and credits

Diapason is free software: you can share it and change it under the terms of the
**GNU General Public License, version 3** (see `LICENSE`). Whoever receives the app can ask for
its source code; the source of each shared version is given together with the app.

It is built on these projects, with thanks:

| Part | Used for | Licence |
|------|----------|---------|
| [Rubber Band Library](https://breakfastquay.com/rubberband/) v4 (`third_party/rubberband`) | Slowing down and transposing | GPL v2 or later |
| [AndroidX Media3 / ExoPlayer](https://github.com/androidx/media) | Playing audio files | Apache 2.0 |
| [Jellyfin Media3 FFmpeg decoder](https://github.com/jellyfin/jellyfin-androidx-media) with [FFmpeg](https://ffmpeg.org) | Reading formats Android lacks | GPL v3 / LGPL v2.1+ |
| [ONNX Runtime](https://onnxruntime.ai) | Running the voice-separation model | MIT |
| Kim_Vocal_2 model, [Ultimate Vocal Remover](https://github.com/Anjok07/ultimatevocalremovergui) project | Separating voice and base (downloaded at first use, not part of the app) | see the project |
| [Salamander Grand Piano](https://freepats.zenvoid.org/Piano/acoustic-grand-piano.html) V3 by Alexander Holm (`app/src/main/assets/piano`, one note every three semitones, shortened; files from the [Tone.js audio](https://github.com/Tonejs/audio) collection) | The sound of the Piano tab | [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) |
| Jetpack Compose, AndroidX, Kotlin, kotlinx | Interface and app code | Apache 2.0 |
