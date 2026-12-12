# EcoSync Release R8 / ProGuard rules
# Tink uses reflection / proto internals in some paths
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
