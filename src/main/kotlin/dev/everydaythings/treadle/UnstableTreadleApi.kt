package dev.everydaythings.treadle

/** The syntax tree and its tokens: public for editors and tools, and free to change between any two versions. */
@RequiresOptIn(
    message = "treadle's syntax tree changes with the language; it is not covered by the 1.x compatibility promise",
    level = RequiresOptIn.Level.WARNING,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.TYPEALIAS)
public annotation class UnstableTreadleApi
