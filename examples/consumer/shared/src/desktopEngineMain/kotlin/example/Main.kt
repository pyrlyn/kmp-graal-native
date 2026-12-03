package example

fun main(args: Array<String>) {
    val instance = Class.forName(args.single()).getDeclaredConstructor().newInstance()
    val value = instance.javaClass.getMethod("suffix").invoke(instance)
    println(commonMessage("KMP") + " " + value)
}

class ReflectiveMessage {
    fun suffix() = "desktopEngine"
}
