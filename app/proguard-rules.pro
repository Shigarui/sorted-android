# Sorted R8 rules.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Keep Shizuku UserService, built-in LocalShellServer (app_process entry point), and AIDL interfaces
-keep class com.shigarui.sorted.shizuku.** { *; }
-keep class com.shigarui.sorted.storage.ShizukuFileService { *; }
-keep class com.shigarui.sorted.storage.LocalShellServer { *; }
-keep class com.shigarui.sorted.storage.LocalShellServer$* { *; }
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-keep class io.github.muntashirakon.adb.** { *; }
-dontwarn io.github.muntashirakon.adb.**
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**

# JSch loads ciphers, KEX and host-key classes by name; Commons Net loads FTP list parsers reflectively
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn org.ietf.jgss.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.slf4j.**
-dontwarn org.bouncycastle.**
-dontwarn org.newsclub.net.unix.**
-dontwarn com.sun.jna.**
-keep class org.apache.commons.net.ftp.parser.** { *; }
-dontwarn org.apache.commons.net.**

# sevenzipjbinding: native 7-Zip JNI (C++ decompression for 7z/RAR)
-keep class net.sf.sevenzipjbinding.** { *; }
-dontwarn net.sf.sevenzipjbinding.**

# junrar: RAR extraction fallback (reflective codec loading)
-keep class com.github.junrar.** { *; }
-dontwarn com.github.junrar.**

# Apache Commons Compress: 7z fallback + TAR/GZip/BZip2/XZ (reflective compressor/archiver lookup)
-keep class org.apache.commons.compress.** { *; }
-dontwarn org.apache.commons.compress.**
-keep class org.tukaani.xz.** { *; }

# Android apksig decodes ASN.1 fields via runtime annotations and reflection.
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,Signature
-keep @interface com.android.apksig.internal.asn1.** { *; }
-keep @com.android.apksig.internal.asn1.Asn1Class class * { *; }
