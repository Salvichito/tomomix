# Native code calls back into these by name.
-keep class com.fluorescente.tomomix.core.NativeEngine { *; }
-keepclassmembers class com.fluorescente.tomomix.core.NativeEngine { native <methods>; }
-keep class com.fluorescente.tomomix.core.LinkPort { native <methods>; }
