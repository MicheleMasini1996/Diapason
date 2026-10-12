# JNI entry points of the Rubber Band engine.
-keepclasseswithmembernames class * {
    native <methods>;
}

# ExoPlayer looks up the FFmpeg renderer by its class name (reflection): keep the name.
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer {
    <init>(...);
}
