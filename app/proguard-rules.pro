# R8 rules for release builds (app/build.gradle.kts). Libraries' own rules come in with them; these
# cover what doesn't.

# youtubedl-android ships no rules. getInfo() fills these from yt-dlp's JSON with Jackson, by reflection.
-keep class com.yausername.youtubedl_android.mapper.** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# It unpacks Python with Apache Commons Compress, whose ExtraFieldUtils makes each zip extra-field class
# from its no-argument constructor, by reflection.
-keep class * implements org.apache.commons.compress.archivers.zip.ZipExtraField { <init>(); }
