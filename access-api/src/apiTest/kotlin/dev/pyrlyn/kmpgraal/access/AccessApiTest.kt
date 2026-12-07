package dev.pyrlyn.kmpgraal.access

import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.NoSuchElementException

/** main()-style checks of the hand-written half of the contract generated code relies on. */
object AccessApiTest {
    private var checks = 0

    private fun eq(expected: Any?, actual: Any?) {
        checks++
        if (expected != actual) throw AssertionError("expected=$expected actual=$actual")
    }

    private fun fails(type: Class<out RuntimeException>, message: String, action: () -> Unit) {
        checks++
        try {
            action()
        } catch (failure: RuntimeException) {
            if (failure.javaClass != type) throw AssertionError("Wrong failure type", failure)
            if (message != failure.message) {
                throw AssertionError("expected message=$message actual=${failure.message}")
            }
            return
        }
        throw AssertionError("Expected ${type.name}: $message")
    }

    // The Kotlin signatures forbid null, but Java callers can still pass it and the contract
    // answers them with a specific NullPointerException, so those checks go through the JVM
    // signature the way a Java caller reaches it.
    private fun <T> asJavaCaller(call: () -> T): T =
        try {
            call()
        } catch (failure: InvocationTargetException) {
            throw failure.targetException
        }

    private val NAME = ParameterAccess("name", String::class.java, false, false)
    private val AGE = ParameterAccess("age", Int::class.java, false, true)
    private val NICK = ParameterAccess("nick", String::class.java, true, true)
    private val USER = listOf(NAME, AGE, NICK)

    private val CLASS_ARRAY: Class<*> = arrayOfNulls<Class<*>>(0).javaClass
    private val BOOLEAN = java.lang.Boolean.TYPE

    private fun parameters() {
        eq("name", NAME.name())
        eq(String::class.java, NAME.type())
        eq(false, NAME.isNullable())
        eq(false, NAME.isOptional())
        eq(true, NICK.isNullable())
        eq(true, AGE.isOptional())
        eq("ParameterAccess.DEFAULT", ParameterAccess.DEFAULT.toString())
        val constructor = ParameterAccess::class.java.getConstructor(String::class.java, Class::class.java, BOOLEAN, BOOLEAN)
        fails(NullPointerException::class.java, "name") {
            asJavaCaller { constructor.newInstance(null, String::class.java, false, false) }
        }
        fails(NullPointerException::class.java, "type") {
            asJavaCaller { constructor.newInstance("x", null, false, false) }
        }
    }

    private fun exactMatching() {
        eq(true, ParameterAccess.matches(USER, String::class.java, Int::class.java, String::class.java))
        eq(true, ParameterAccess.matches(emptyList()))
        // No boxing, widening or supertype matching: each would silently pick another overload.
        eq(false, ParameterAccess.matches(USER, String::class.java, Int::class.javaObjectType, String::class.java))
        eq(false, ParameterAccess.matches(USER, CharSequence::class.java, Int::class.java, String::class.java))
        eq(false, ParameterAccess.matches(USER, String::class.java, Long::class.java, String::class.java))
        eq(false, ParameterAccess.matches(USER, String::class.java, Int::class.java))
        val matches = ParameterAccess::class.java.getMethod("matches", List::class.java, CLASS_ARRAY)
        eq(false, asJavaCaller { matches.invoke(null, USER, arrayOf<Class<*>?>(String::class.java, Int::class.java, null)) })
        fails(NullPointerException::class.java, "types") { asJavaCaller { matches.invoke(null, USER, null) } }
    }

    private fun defaultMasks() {
        val keep: Any = ParameterAccess.DEFAULT
        eq(0, ParameterAccess.defaultMask(USER, arrayOf<Any?>("a", 1, "n")))
        eq(0, ParameterAccess.defaultMask(USER, arrayOf<Any?>("a", 1, null)))
        eq(1, ParameterAccess.defaultMask(USER, arrayOf<Any?>("a", keep, "n")))
        eq(2, ParameterAccess.defaultMask(USER, arrayOf<Any?>("a", 1, keep)))
        eq(3, ParameterAccess.defaultMask(USER, arrayOf<Any?>("a", keep, keep)))
        eq(0, ParameterAccess.defaultMask(emptyList(), arrayOf<Any?>()))
        fails(IllegalArgumentException::class.java, "Expected 3 arguments, got 2") {
            ParameterAccess.defaultMask(USER, arrayOf<Any?>("a", 1))
        }
        fails(IllegalArgumentException::class.java, "Parameter has no default value: name") {
            ParameterAccess.defaultMask(USER, arrayOf<Any?>(keep, 1, "n"))
        }
        fails(NullPointerException::class.java, "Parameter is not nullable: name") {
            ParameterAccess.defaultMask(USER, arrayOf<Any?>(null, 1, "n"))
        }
        fails(NullPointerException::class.java, "Parameter is not nullable: age") {
            ParameterAccess.defaultMask(USER, arrayOf<Any?>("a", null, "n"))
        }
        val defaultMask = ParameterAccess::class.java.getMethod("defaultMask", List::class.java, Array<Any>::class.java)
        fails(NullPointerException::class.java, "arguments") { asJavaCaller { defaultMask.invoke(null, USER, null) } }

        val optional = List(ParameterAccess.MAX_OPTIONAL + 1) { index -> ParameterAccess("p$index", Int::class.java, false, true) }
        val defaults = Array<Any?>(optional.size) { keep }
        eq(63, ParameterAccess.defaultMask(optional.subList(0, 6), arrayOf<Any?>(keep, keep, keep, keep, keep, keep)))
        fails(IllegalArgumentException::class.java, "More optional parameters than a default mask holds") {
            ParameterAccess.defaultMask(optional, defaults)
        }
    }

    private class Sample(val name: String, var age: Int)

    private fun sampleConstructor(parameters: List<ParameterAccess>, defaultAge: Int): ConstructorAccess<Sample> =
        object : ConstructorAccess<Sample> {
            override fun parameters(): List<ParameterAccess> = parameters
            override fun newInstance(vararg arguments: Any?): Sample {
                val mask = ParameterAccess.defaultMask(parameters, arguments)
                return Sample(arguments[0] as String, if (mask == 0 && arguments.size == 2) arguments[1] as Int else defaultAge)
            }
        }

    private fun sampleFunction(name: String, parameters: List<ParameterAccess>): FunctionAccess =
        object : FunctionAccess {
            override fun name(): String = name
            override fun parameters(): List<ParameterAccess> = parameters
            override fun invoke(receiver: Any?, vararg arguments: Any?): Any? {
                ParameterAccess.defaultMask(parameters, arguments)
                return name + parameters.size + (receiver as Sample).name
            }
        }

    private val AGE_PROPERTY = object : PropertyAccess {
        override fun name(): String = "age"
        override fun type(): Class<*> = Int::class.java
        override fun isNullable(): Boolean = false
        override fun isWritable(): Boolean = true
        override fun get(receiver: Any?): Any? = (receiver as Sample).age
        override fun set(receiver: Any?, value: Any?) {
            (receiver as Sample).age = value as Int
        }
    }

    private val SAMPLE: TypeAccess<Sample> = object : TypeAccess<Sample> {
        private val constructors = listOf(
            sampleConstructor(listOf(NAME), 7), sampleConstructor(listOf(NAME, AGE), 9))
        private val functions = listOf(
            sampleFunction("greet", emptyList()), sampleFunction("greet", listOf(NAME)), sampleFunction("greet", listOf(AGE)))
        override fun key(): String = "sample.Sample"
        override fun type(): Class<Sample> = Sample::class.java
        override fun objectInstance(): Sample? = null
        override fun constructors(): List<ConstructorAccess<Sample>> = constructors
        override fun properties(): List<PropertyAccess> = listOf(AGE_PROPERTY)
        override fun functions(): List<FunctionAccess> = functions
    }

    private val FACTORY = object : FactoryAccess {
        override fun key(): String = "sample.make"
        override fun parameters(): List<ParameterAccess> = listOf(NAME)
        override fun create(vararg arguments: Any?): Any? = Sample(arguments[0] as String, 1)
    }

    private val REGISTRY = object : AccessRegistry {
        override fun schemaVersion(): Int = 1
        override fun types(): List<TypeAccess<*>> = listOf(SAMPLE)
        override fun find(key: String): TypeAccess<*>? = if (key == SAMPLE.key()) SAMPLE else null
        override fun factories(): List<FactoryAccess> = listOf(FACTORY)
    }

    private fun lookups() {
        eq(SAMPLE, REGISTRY.require("sample.Sample"))
        eq(null, REGISTRY.find("sample.Missing"))
        fails(NoSuchElementException::class.java, "No generated static access for key sample.Missing") {
            REGISTRY.require("sample.Missing")
        }
        val require = AccessRegistry::class.java.getMethod("require", String::class.java)
        fails(NullPointerException::class.java, "key") { asJavaCaller { require.invoke(REGISTRY, null) } }

        eq(7, SAMPLE.constructor(String::class.java).newInstance("a").age)
        eq(3, SAMPLE.constructor(String::class.java, Int::class.java).newInstance("a", 3).age)
        eq(9, SAMPLE.constructor(String::class.java, Int::class.java).newInstance("a", ParameterAccess.DEFAULT).age)
        fails(NoSuchElementException::class.java, "No generated constructor sample.Sample()") {
            SAMPLE.constructor()
        }
        fails(NoSuchElementException::class.java, "No generated constructor sample.Sample(java.lang.Object, int[])") {
            SAMPLE.constructor(Any::class.java, IntArray::class.java)
        }

        val instance = Sample("n", 4)
        eq("greet0n", SAMPLE.function("greet").invoke(instance))
        eq("greet1n", SAMPLE.function("greet", String::class.java).invoke(instance, "x"))
        eq("greet1n", SAMPLE.function("greet", Int::class.java).invoke(instance, 1))
        fails(NoSuchElementException::class.java, "No generated function sample.Sample.greet(java.lang.Integer)") {
            SAMPLE.function("greet", Int::class.javaObjectType)
        }
        fails(NoSuchElementException::class.java, "No generated function sample.Sample.missing()") {
            SAMPLE.function("missing")
        }

        val age = SAMPLE.property("age")
        eq(4, age.get(instance))
        age.set(instance, 5)
        eq(5, instance.age)
        fails(NoSuchElementException::class.java, "No generated property sample.Sample.name") {
            SAMPLE.property("name")
        }

        eq(FACTORY, REGISTRY.factory("sample.make", String::class.java))
        fails(NoSuchElementException::class.java, "No generated factory sample.make()") {
            REGISTRY.factory("sample.make")
        }
        fails(NoSuchElementException::class.java, "No generated factory sample.other(java.lang.String)") {
            REGISTRY.factory("sample.other", String::class.java)
        }
    }

    /**
     * The Java-facing shape that generated code and Java callers link against: default methods stay
     * real JVM default methods, the statics stay static members of the same class. Reflection is
     * fine here; it is the artifact itself that must not use it.
     */
    private fun javaShape() {
        val classes = CLASS_ARRAY
        val strings = String::class.java
        for ((owner, name, types) in listOf(
            Triple(AccessRegistry::class.java, "require", arrayOf(strings)),
            Triple(AccessRegistry::class.java, "factory", arrayOf(strings, classes)),
            Triple(TypeAccess::class.java, "constructor", arrayOf(classes)),
            Triple(TypeAccess::class.java, "property", arrayOf(strings)),
            Triple(TypeAccess::class.java, "function", arrayOf(strings, classes)),
        )) {
            val method = owner.getMethod(name, *types)
            eq(true, method.isDefault)
            eq(false, Modifier.isAbstract(method.modifiers))
        }
        for (name in listOf("factory", "constructor", "function")) {
            val owner = if (name == "factory") AccessRegistry::class.java else TypeAccess::class.java
            eq(true, owner.methods.single { it.name == name }.isVarArgs)
        }
        val default = ParameterAccess::class.java.getField("DEFAULT")
        eq(true, Modifier.isStatic(default.modifiers) && Modifier.isFinal(default.modifiers) && Modifier.isPublic(default.modifiers))
        eq(true, Modifier.isFinal(ParameterAccess::class.java.modifiers))
        for (name in listOf("matches", "defaultMask")) {
            val method = ParameterAccess::class.java.methods.single { it.name == name }
            eq(true, Modifier.isStatic(method.modifiers))
        }
    }

    /**
     * The artifact promises reflection-free adapters, so its own class files must not link the
     * reflection or method-handle APIs either. Constant-pool text is enough: a call cannot exist
     * without the owner class name in the pool.
     */
    @Throws(IOException::class)
    private fun linksNoReflection(classes: Path) {
        val forbidden = listOf("java/lang/reflect/", "java/lang/invoke/", "kotlin/reflect/", "forName")
        val files = Files.walk(classes).use { stream ->
            stream.filter { path -> path.toString().endsWith(".class") }.sorted().toList()
        }
        for (file in files) {
            val text = String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1)
            for (token in forbidden) {
                checks++
                if (text.contains(token)) throw AssertionError("${file.fileName} links $token")
            }
        }
        // Guards the scan itself against an empty or wrong directory.
        eq(true, Files.isRegularFile(classes.resolve("dev/pyrlyn/kmpgraal/access/AccessRegistry.class")))
    }

    @JvmStatic
    @Throws(IOException::class)
    fun main(args: Array<String>) {
        parameters()
        exactMatching()
        defaultMasks()
        lookups()
        javaShape()
        linksNoReflection(Path.of(args[0]))
        println("PASS: $checks access API checks")
    }
}
