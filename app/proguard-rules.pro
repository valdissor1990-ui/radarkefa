# R8: сохранить имена только там, где нужно отражение.
-keepattributes Signature
-keepattributes *Annotation*
-keep class org.json.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**

# Модели не сериализуются отражением — можно обфусцировать.
-keepclassmembers class ru.kefa.app.** { <init>(...); }
