# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class app.keyflow.core.** { *** Companion; }
-keepclasseswithmembers class app.keyflow.core.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class app.keyflow.core.**$$serializer { *; }
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
