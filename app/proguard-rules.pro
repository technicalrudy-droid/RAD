# RAD ProGuard / R8 rules

# Preserve protocol wire classes if minification is enabled in release builds
-keep class com.rad.core.** { *; }

# Keep Netty and JCTools classes used by hivemq-mqtt-client when enabled
-keep class io.netty.** { *; }
-dontwarn io.netty.**
-keep class org.jctools.** { *; }
-dontwarn org.jctools.**
-keep class com.hivemq.client.** { *; }
-dontwarn com.hivemq.client.**
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
