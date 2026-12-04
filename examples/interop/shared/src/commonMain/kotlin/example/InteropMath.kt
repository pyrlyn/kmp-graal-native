package example

/** Common KMP code, not a JVM-specific implementation. */
fun checkedAdd(a: Int, b: Int): Int {
    val sum = a.toLong() + b.toLong()
    if (sum < Int.MIN_VALUE || sum > Int.MAX_VALUE) throw ArithmeticException("overflow")
    return sum.toInt()
}
