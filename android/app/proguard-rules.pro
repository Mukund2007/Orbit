# EcoSync Release R8 / ProGuard rules
#
# Consumer rules bundled by dependencies (verified in build/outputs/mapping/release/configuration.txt):
# - Tink (com.google.crypto.tink:tink-android): ships shaded protobuf GeneratedMessageLite keep rules.
# - OkHttp (com.squareup.okhttp3:okhttp): ships okhttp3.pro keeping PublicSuffixDatabase & platform checks.
# - ML Kit / Google Code Scanner (play-services-code-scanner): ships Play Services SafeParcelable /
#   ReflectedParcelable / @KeepName / @DynamiteApi rules.
# - Jetpack Compose: ships runtime/ui/lifecycle-runtime-compose keep rules.
# - org.json: provided by Android framework bootclasspath (android.jar); not shrunk or obfuscated.

# Optional TLS/crypto providers probed reflectively by OkHttp on non-Android JVMs
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
