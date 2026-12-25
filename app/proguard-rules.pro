-keep class ai.onnxruntime.** { *; }
-keep class dev.naistudio.NativePixai { *; }
-keep class dev.naistudio.NativeSr { *; }

# These types are persisted locally using Gson with stable field names.
-keep class dev.naistudio.AutomationSettings { *; }
-keep class dev.naistudio.Options { *; }
-keep class dev.naistudio.Reference { *; }
-keep class dev.naistudio.Role { *; }
-keep class dev.naistudio.Record { *; }
-keep class dev.naistudio.Shortcut { *; }
-keep class dev.naistudio.StyleSettings { *; }
-keep class dev.naistudio.ArtistWeight { *; }
-keep class dev.naistudio.Protection { *; }
