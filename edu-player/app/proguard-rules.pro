# ReVanced Edu Player — keep rules.
#
# Open-source app: obfuscation buys nothing but hurts crash reports, so keep
# app classes and line numbers. Dependency shrinking still applies (that is
# where the release APK size comes from).
-keep class app.revanced.eduplayer.** { *; }
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Media3 and OkHttp ship consumer rules; add app-specific rules here as needed.
