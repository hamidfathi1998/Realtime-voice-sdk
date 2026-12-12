# SDK entry points use direct calls, not reflection. No keep-all rule is needed.
# Preserve generic and Kotlin annotation metadata for tools inspecting public APIs.
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
