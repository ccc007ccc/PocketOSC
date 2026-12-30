# ONNX Runtime and the MediaPipe graph use class and callback names from JNI.
-keep class ai.onnxruntime.** { *; }
-keep class com.google.mediapipe.framework.** { *; }
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }

# These optional profiler and graph-template protos are absent from Tasks Vision.
-dontwarn com.google.mediapipe.proto.CalculatorProfileProto$CalculatorProfile
-dontwarn com.google.mediapipe.proto.GraphTemplateProto$CalculatorGraphTemplate

# Room 2.5 instantiates WorkManager's generated database via reflection.
-keep class androidx.work.impl.WorkDatabase_Impl { public <init>(); }

# Flogger finds its caller by walking the stack. Keep those frames intact.
-keep class com.google.common.flogger.** { *; }

# The Vosk adapter maps these method names to the runtime's exported C symbols.
-keep interface io.pocketosc.extension.vosk.VoskApi { *; }
-keep class com.sun.jna.** { *; }
-dontwarn java.awt.**
