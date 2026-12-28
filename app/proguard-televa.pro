# Conservative Televa optimization: preserve all dynamically used app classes,
# members, Kotlin/JNI names and Android component/resource entry points.
# R8 still shrinks unreachable dependency code and performs safe optimization.
-dontobfuscate
-keep,allowoptimization class ru.jeronimo701.evatv.** { *; }
# Extension loaded by class name in DefaultRenderersFactory; native code calls
# Java methods/fields (including getOutputBuffer) by exact name and descriptors.
-keep class androidx.media3.decoder.ffmpeg.** { *; }
# HLS dynamically instantiated by DefaultMediaSourceFactory. Consumer rules also
# cover it, explicit full factory preservation for the IPTV-critical path.
-keep class androidx.media3.exoplayer.hls.HlsMediaSource$Factory { *; }
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod
