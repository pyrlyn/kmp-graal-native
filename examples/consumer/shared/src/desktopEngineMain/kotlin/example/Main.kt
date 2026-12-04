package example

import dev.pyrlyn.kmpgraal.runtime.NativeResources
import dev.pyrlyn.kmpgraal.runtime.RuntimeEnvironment
import java.nio.file.Files

fun main(args: Array<String>) {
    val instance = Class.forName(args.single()).getDeclaredConstructor().newInstance()
    val value = instance.javaClass.getMethod("suffix").invoke(instance)
    println(commonMessage("KMP") + " " + value)
    check(!RuntimeEnvironment.isNativeImageBuildTime())
    val native = RuntimeEnvironment.isNativeImageRuntime()
    check(RuntimeEnvironment.isNativeExecutable() == native)
    check(!RuntimeEnvironment.isNativeSharedLibrary())
    println(if (native) "RUNTIME=native-executable" else "RUNTIME=jvm")
    val resource = NativeResources.materialize(ReflectiveMessage::class.java, "/interop/payload.txt", 64)
    val path = resource.path()
    resource.use { check(Files.readString(path) == "KMP runtime payload\n") }
    check(!Files.exists(path))
    println("RESOURCE_CLEANUP=ok")
}

class ReflectiveMessage {
    fun suffix() = "desktopEngine"
}
