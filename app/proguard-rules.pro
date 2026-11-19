# Ktor
-keepclassmembers class * {
    @io.ktor.server.routing.* *;
}

# Desugaring
-dontwarn java.lang.invoke.LambdaMetafactory
