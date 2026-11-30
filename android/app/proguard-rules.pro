# R8 is disabled for V1.0 (see build.gradle.kts). Rules kept for when it is enabled.
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions
-keep,includedescriptorclasses class com.aicryptotrader.app.**$$serializer { *; }
-keepclassmembers class com.aicryptotrader.app.** { *** Companion; }
-keepclasseswithmembers class com.aicryptotrader.app.** { kotlinx.serialization.KSerializer serializer(...); }
