package androidx.compose.runtime

// Stand-in with the real qualified name: the generator refuses by name, and the fixture must not
// pull in the Compose runtime to say so.
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE, AnnotationTarget.PROPERTY_GETTER)
annotation class Composable
