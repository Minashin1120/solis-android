-keepattributes *Annotation*
-keepclassmembers class * {
    @kotlinx.serialization.SerialName <fields>;
}
-keep class com.solis.sns.data.** { *; }
-keep class com.solis.sns.mcp.** { *; }
