# Preserve native JNI bridge methods called from librge_android.so
-keep class com.rge.bridge.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# Preserve Room entities, DAOs, and generated database classes
-keep class com.rge.aistudio.data.** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }

# Preserve Tink / Android Keystore reflection classes
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**
