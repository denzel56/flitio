# Ktor
-keepclassmembers class * {
    @io.ktor.server.routing.* *;
}

# Ktor 3.6: io.ktor.util.debug.IntellijIdeaDebugDetector ссылается на
# java.lang.management.{ManagementFactory,RuntimeMXBean} — этих классов нет на
# Android, детектор отладки на устройстве не выполняется (issue #28 §6, R8 error)
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean

# Desugaring
-dontwarn java.lang.invoke.LambdaMetafactory
