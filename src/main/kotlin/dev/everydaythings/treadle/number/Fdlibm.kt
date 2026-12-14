package dev.everydaythings.treadle.number

/** The primitives' math, fdlibm 5.3's doubles via `StrictMath`, as `Math` may differ in the last bit (SPEC §5.4). */
internal object Fdlibm {
    fun exp(x: Double): Double = StrictMath.exp(x)

    fun ln(x: Double): Double = StrictMath.log(x)

    fun log10(x: Double): Double = StrictMath.log10(x)

    /** `__ieee754_pow`: every power that is not exact (SPEC §5.3), `10^e` for a level among them. */
    fun pow(x: Double, y: Double): Double = StrictMath.pow(x, y)
}
