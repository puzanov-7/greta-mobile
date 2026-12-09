# ═══════════════════════════════════════════════════════════════
#  R8 / OBFUSCATION — защита от реверса
# ═══════════════════════════════════════════════════════════════
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-keepattributes SourceFile,LineNumberTable
# Скрываем имена файлов в стектрейсах (не даём читать структуру)
-renamesourcefileattribute SourceFile

# ─── kotlinx.serialization ────────────────────────────────────
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class app.lavina.greta.**$$serializer { *; }
-keepclassmembers class app.lavina.greta.** { *** Companion; }
-keepclasseswithmembers class app.lavina.greta.** { kotlinx.serialization.KSerializer serializer(...); }

# ─── Ktor ─────────────────────────────────────────────────────
-keep class io.ktor.** { *; }
-dontwarn io.ktor.**
-keep class kotlinx.coroutines.** { *; }
-dontwarn kotlinx.coroutines.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.slf4j.**

# ─── Compose ──────────────────────────────────────────────────
-dontwarn androidx.compose.**

# ─── ЗАЩИТА: классы безопасности не переименовывать в public API,
#     но и не оставлять читаемых имён внутренней логики ─────────
# SecurityGuard / Updater / Secrets обфусцируются как обычно —
# читаемых имён «root», «signature» в DEX не остаётся.

# ─── Убираем отладочные вызовы ────────────────────────────────
-assumenosideeffects class android.util.Log {
    public static *** d(...);
    public static *** v(...);
    public static *** i(...);
    public static *** w(...);
    public static *** e(...);
}

# ─── Убираем строки с именами классов в сообщениях ────────────
-adaptclassstrings
