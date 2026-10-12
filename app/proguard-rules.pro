# JNI entry points of the Rubber Band engine.
-keepclasseswithmembernames class * {
    native <methods>;
}

# ONNX Runtime's native code calls back into its Java classes by name.
-keep class ai.onnxruntime.** { *; }

# ExoPlayer looks up the FFmpeg renderer by its class name (reflection): keep the name.
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer {
    <init>(...);
}
