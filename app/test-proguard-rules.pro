# Error Prone's compile-time annotation references the javac model, which is not
# part of Android. The instrumentation runtime does not use this annotation.
-dontwarn javax.lang.model.element.Modifier
