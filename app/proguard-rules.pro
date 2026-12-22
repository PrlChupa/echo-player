# R8 drops the code nobody calls and speeds up the rest. These rules name what it can't see being used.

# Names stay as they are: the journal and crash reports people send are read by eye. Shrinking and
# optimizing, which is where the speed comes from, work the same without renaming. Line numbers do
# change: app/build/outputs/mapping/release/mapping.txt of the same version turns them back (retrace).
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*

# Rhino runs YouTube's player script and finds its own classes and methods by name.
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
# Desktop Java it mentions but never reaches on Android.
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**
-dontwarn org.mozilla.javascript.tools.**

# NewPipeExtractor picks the "2 days ago" patterns by language name.
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }

# Protobuf lite reads the fields of its messages by name.
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }
