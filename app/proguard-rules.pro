# Keep generic signatures, annotations, and inner classes for Gson, Retrofit, and Firebase deserialization.
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes InnerClasses

# Keep Firebase RTDB / Firestore / OSRM DTOs intact across R8 shrinking/obfuscation.
-keep class com.unishuttle.app.data.remote.dto.** { *; }
-keepclassmembers class com.unishuttle.app.data.remote.dto.** { *; }
-keep interface com.unishuttle.app.data.remote.api.** { *; }
-keep class com.unishuttle.app.domain.model.** { *; }
-keep class com.unishuttle.app.data.remote.BackendException { *; }

# Gson TypeToken and reflection safety
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken

# Retrofit / OkHttp
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
