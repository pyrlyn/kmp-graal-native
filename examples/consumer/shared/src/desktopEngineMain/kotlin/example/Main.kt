package example

import dev.pyrlyn.kmpgraal.access.StaticAccess
import dev.pyrlyn.kmpgraal.runtime.NativeResources
import dev.pyrlyn.kmpgraal.runtime.RuntimeEnvironment
import java.nio.file.Files

/** The "without adapter" entry point: the type is found and called through reflection. */
fun main(args: Array<String>) {
    val instance = Class.forName(args.single()).getDeclaredConstructor().newInstance()
    report(instance.javaClass.getMethod("suffix").invoke(instance))
}

/** Everything after the lookup, shared so both entry points can only differ in how [value] was obtained. */
fun report(value: Any?) {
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

// Source-retained: the class file is the same with or without the annotation, so the reflective
// entry point above keeps working unchanged next to the generated adapter.
@StaticAccess
class ReflectiveMessage {
    fun suffix() = "desktopEngine"
}
