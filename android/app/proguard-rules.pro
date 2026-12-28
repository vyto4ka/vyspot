# Keep JNI entry points for Rust userspace dataplane and CPU affinity helper
-keep class com.vyto4ka.vyspot.service.DataplaneJni {
    *;
}
-keep class com.vyto4ka.vyspot.NativeHelper {
    *;
}

# Keep Shizuku API & Binder IPC stubs/proxies
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**

# Keep libadb-android & Conscrypt/TLS reflection (Class.forName in SslUtils & PairingConnectionCtx)
-keep class io.github.muntashirakon.adb.** { *; }
-dontwarn io.github.muntashirakon.adb.**
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**

# Keep BouncyCastle ASN.1 / JCA providers
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
