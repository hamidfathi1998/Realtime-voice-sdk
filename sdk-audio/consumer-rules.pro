# Native Android adapters use direct calls, not JNI or reflective class lookup.
# Do not keep the entire library; let the consumer's R8 remove unused audio paths.
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
