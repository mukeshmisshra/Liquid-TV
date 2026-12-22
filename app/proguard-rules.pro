-keepattributes *Annotation*
-dontwarn androidx.**

# Own-TV setup (libadb + TLS 1.3 via Conscrypt, keys/certs via BouncyCastle)
-keep class io.github.muntashirakon.adb.** { *; }
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn io.github.muntashirakon.**
-dontwarn com.android.org.conscrypt.**
-dontwarn org.apache.harmony.xnet.provider.jsse.**
