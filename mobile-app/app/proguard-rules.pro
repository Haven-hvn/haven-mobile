# Haven Mobile — R8/ProGuard rules
#
# Minification is ON for the release build type (debug builds stay unminified for
# stack-trace fidelity). The rules below were written while the reasons were fresh;
# the CI startup-smoke job boots the minified x86_64 release APK, which is the
# regression gate for the entry-point paths. Reflection-heavy library surfaces the
# smoke cannot reach (live wallet signing, XMTP inbox sync) are kept broad on
# purpose — shrink the app's own code and resources, not their contracts.

# ── Kotlin / coroutines ──────────────────────────────────────────────────────────────────────
-dontwarn kotlinx.coroutines.**
-keepclassmembers class kotlinx.coroutines.** { volatile <fields>; }

# ── Reflection-driven serialization of domain payloads ───────────────────────────────────────
# Arkiv responses are parsed with org.json rather than reflection, but kotlinx-serialization is
# on the classpath for future use; its generated serializers must survive.
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}

# ── Room ─────────────────────────────────────────────────────────────────────────────────────
# Entities and DAOs are referenced by generated code and by name in queries. The whole mirror
# package is kept: Room resolves HavenMirrorDatabase_Impl reflectively from the database class
# name at builder time, and a renamed/absent impl is a startup crash R8 cannot see.
-keep class haven.mobile.core.cache.mirror.** { *; }
-dontwarn androidx.room.paging.**

# ── Hilt / Dagger ────────────────────────────────────────────────────────────────────────────
# Hilt ships its own consumer rules; these cover the injected constructors R8 cannot see used.
-keepclasseswithmembernames,includedescriptorclasses class * {
    @javax.inject.Inject <init>(...);
}

# ── Media3 ───────────────────────────────────────────────────────────────────────────────────
# ExoPlayer instantiates renderers and extractors reflectively by class name.
-keep class androidx.media3.exoplayer.** { *; }
-dontwarn androidx.media3.**

# ── WalletConnect / Reown ────────────────────────────────────────────────────────────────────
# Relay payloads are Moshi/Gson-shaped models resolved by name at runtime.
-keep class com.reown.** { *; }
-dontwarn com.reown.**
-keep class com.squareup.moshi.** { *; }
-keepclassmembers class * {
    @com.squareup.moshi.Json <fields>;
}

# ── XMTP / WalletConnect legacy packages ───────────────────────────────────────────────────
# XMTP's client crosses JNI into MLS and builds protobuf payloads by reflection; WalletConnect's
# pre-Reown package name still appears in relay code paths. Broad keeps: these are library
# surfaces the emulator smoke cannot fully exercise (no wallet, no live inbox), so shrinking
# decides nothing here — the app's own code and resources are the shrink target.
-keep class org.xmtp.** { *; }
-dontwarn org.xmtp.**
-keep class com.walletconnect.** { *; }
-dontwarn com.walletconnect.**

# ── ic-kotlin (Candid / agent transport) ─────────────────────────────────────────────────────
# Candid encode/decode walks sealed-class hierarchies; keep the value model intact.
-keep class dev.ic.kotlin.candid.** { *; }
-dontwarn dev.ic.kotlin.**

# ── foc-cache ────────────────────────────────────────────────────────────────────────────────
-keep class cloud.filecoin.foc.cache.** { *; }
-dontwarn cloud.filecoin.foc.cache.**

# ── OkHttp ───────────────────────────────────────────────────────────────────────────────────
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**

# ── Netty (transitive via web3j / vertx) ─────────────────────────────────────────────────────
# Netty's Hidden$NettyBlockHoundIntegration references optional Reactor BlockHound SPI.
-dontwarn reactor.blockhound.**

# ── VetKeys JNI boundary ─────────────────────────────────────────────────────────────────────────
# The Rust exports link by exact class/method name
# (Java_haven_mobile_core_haven_aol_vetkeys_VetKeysNative_*); renaming either side breaks
# sealed unlock at runtime with UnsatisfiedLinkError.
-keep class haven.mobile.core.haven.aol.vetkeys.VetKeysNative { *; }

# ── Play Services presence probe ─────────────────────────────────────────────────────────────
# ReownBootstrap detects optional Play Services via Class.forName("...GoogleApiAvailability")
# (guarded — failure just skips wallet init). Keep the entry point so the probe keeps working
# in minified builds instead of relying on R8's string-literal forName handling.
-keep class com.google.android.gms.common.GoogleApiAvailability { *; }

# ── Crash triage ─────────────────────────────────────────────────────────────────────────────
# No third-party crash reporter in v1 (requirements §6), so line numbers are the only thing
# standing between a user-reported stack trace and a fix.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
