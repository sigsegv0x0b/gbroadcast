# kotlinx.serialization (manual speakers list in SharedPreferences)
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class * { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class app.homebroadcast.data.**$$serializer { *; }
-keepclassmembers class app.homebroadcast.data.** { *** Companion; }
-keepclasseswithmembers class app.homebroadcast.data.** { kotlinx.serialization.KSerializer serializer(...); }
