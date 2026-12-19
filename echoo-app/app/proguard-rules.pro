-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class com.echoo.app.** { *; }
-keepclassmembers class com.echoo.app.bridge.EchooAndroidBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class androidx.work.** { *; }
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
-keep,includedescriptorclasses class com.echoo.app.**$$serializer { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn androidx.work.**
