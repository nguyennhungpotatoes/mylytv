# media3 ships its own consumer rules; keep our app entry points.
-keep class com.faizi.tvchannels.** { *; }
# Lịch âm phải giữ nguyên thuật toán khi R8 tối ưu (minify release).
-keep class com.faizi.tvchannels.LunarDate { *; }
-dontwarn org.checkerframework.**
-dontwarn javax.annotation.**

# Conscrypt is loaded defensively at runtime; retain provider and native bridge classes.
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**
