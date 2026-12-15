-keep class uniffi.** { *; }
-keep class com.sun.jna.** { *; }
-keep class dev.serverlauncher.data.Storage { native <methods>; javax.crypto.Cipher gate(byte[]); }
-keep class dev.serverlauncher.data.VaultProtection { native <methods>; }

# JNA's desktop window helpers reference AWT. No Android entry point calls them.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
