# Add project specific ProGuard rules here.
proguard-files:
    - proguard-android-optimize.txt
    - proguard-rules.pro

# Ktor
-keepclassmembers class * {
    @io.ktor.server.routing.* *;
}

# Desugaring
-dontwarn java.lang.invoke.LambdaMetafactory
