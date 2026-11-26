# Keep every class with JNI entry points.
-keepclasseswithmembernames class * {
    native <methods>;
}

# Release: drop verbose and debug logging calls.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
