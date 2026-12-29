# Paho lädt sein Netzwerkmodul per ServiceLoader/Reflection
-keep class org.eclipse.paho.client.mqttv3.** { *; }
-keepnames class org.eclipse.paho.** { *; }
-dontwarn org.eclipse.paho.**
# Bouncy Castle: nur die genutzten Klassen bleiben, Reflection wird nicht genutzt
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
# Eigene Klassen behalten lesbare Namen (Stacktraces in HA-Logs)
-keepnames class de.phonerevive.** { *; }
-keep class de.phonerevive.app.AdminReceiver { *; }
-keepattributes SourceFile,LineNumberTable
