# media3 ships its own consumer rules; keep our app entry points.
-keep class com.faizi.tvchannels.** { *; }
-dontwarn org.checkerframework.**
-dontwarn javax.annotation.**

# Conscrypt is loaded defensively at runtime; retain provider and native bridge classes.
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**
