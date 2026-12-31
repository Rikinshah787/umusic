# NewPipe Extractor runs YouTube's player script in Rhino, which finds its own classes by name.
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter

# Rhino mentions desktop Java classes that Android doesn't have. The extractor never reaches them.
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**
-dontwarn org.mozilla.javascript.tools.**

# Loaded by name for each language.
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }

# Protobuf reads message fields by name.
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite {
    <fields>;
}
