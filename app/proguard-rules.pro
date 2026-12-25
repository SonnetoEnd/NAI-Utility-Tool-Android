-keep class ai.onnxruntime.** { *; }
-keep class com.sonneto.naitoolandroid.NativePixai { *; }
-keep class com.sonneto.naitoolandroid.NativeSr { *; }
-keep class com.sonneto.naitoolandroid.ShadeGuard { public static void main(java.lang.String[]); }

# These types are persisted locally using Gson with stable field names.
-keep class com.sonneto.naitoolandroid.AutomationSettings { *; }
-keep class com.sonneto.naitoolandroid.Options { *; }
-keep class com.sonneto.naitoolandroid.Reference { *; }
-keep class com.sonneto.naitoolandroid.Role { *; }
-keep class com.sonneto.naitoolandroid.Record { *; }
-keep class com.sonneto.naitoolandroid.Shortcut { *; }
-keep class com.sonneto.naitoolandroid.StyleSettings { *; }
-keep class com.sonneto.naitoolandroid.ArtistWeight { *; }
-keep class com.sonneto.naitoolandroid.Protection { *; }
