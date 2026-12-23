# Keep JNI entrypoints called from libdualroute.so (engine/jni_bridge.c)
-keep class com.dualroute.app.core.NativeEngine {
    native <methods>;
}

-keep interface com.dualroute.app.core.NativeCallback {
    boolean protectFd(int);
    int resolveOwnerUid(int, java.lang.String, int, java.lang.String, int);
}

-keep class * implements com.dualroute.app.core.NativeCallback {
    public boolean protectFd(int);
    public int resolveOwnerUid(int, java.lang.String, int, java.lang.String, int);
}

# Tink protobuf & Keystore integration safety
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**

# ZXing QR scanner (Apache-2.0)
-keep class com.journeyapps.barcodescanner.** { *; }
-dontwarn com.google.zxing.**

# SnakeYAML SafeConstructor (Apache-2.0, unused desktop java.beans references)
-keep class org.yaml.snakeyaml.constructor.SafeConstructor** { *; }
-dontwarn org.yaml.snakeyaml.**
-dontwarn java.beans.**
