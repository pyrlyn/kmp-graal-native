package dev.pyrlyn.kmpgraal.access.codegen.fixture

import dev.pyrlyn.kmpgraal.access.AccessRegistry
import dev.pyrlyn.kmpgraal.access.ParameterAccess
import dev.pyrlyn.kmpgraal.access.TypeAccess
import fixture.Catalog
import fixture.Color
import fixture.Crate
import fixture.Defaults
import fixture.Depot
import fixture.Derived
import fixture.Dial
import fixture.Excluding
import fixture.Generics
import fixture.Headers
import fixture.Holder
import fixture.IntMeasure
import fixture.Keywords
import fixture.Nullables
import fixture.Outer
import fixture.Overloads
import fixture.Product
import fixture.Square
import fixture.generated.FixtureAccess
import fixture.keep.IntSink
import fixture.keep.Legacy
import fixture.keep.Level
import fixture.keep.Limits
import fixture.keep.Table
import fixture.keep.Tag
import fixture.keep.topLevelFlag
import java.io.File
import java.lang.reflect.Modifier

/**
 * main()-style behaviour tests of the committed golden output, compiled by the real compiler:
 * what the adapters do, that their lookup types are the ones `java.lang.reflect` reports, and
 * that every generated metadata entry names a JVM member that exists. Only this test reflects;
 * the code under test must not.
 *
 * The `portable` part reflects on nothing but the members `@KeepReflection` keeps, and prints
 * what it finds: `scripts/access-native-smoke.sh` builds it as a strict Native Image and requires
 * the output of the JVM run, line for line.
 */
private var checks = 0
private val DEFAULT: Any = ParameterAccess.DEFAULT

private fun eq(expected: Any?, actual: Any?) {
    checks++
    if (expected != actual) throw AssertionError("expected=$expected actual=$actual")
}

private inline fun <reified E : Throwable> fails(action: () -> Unit) {
    checks++
    try {
        action()
    } catch (failure: Throwable) {
        if (failure is E) return
        throw AssertionError("Expected ${E::class.java.name}", failure)
    }
    throw AssertionError("Expected ${E::class.java.name}")
}

private fun type(key: String): TypeAccess<*> = FixtureAccess.require(key)

private val STRING = String::class.java
private val INT = Int::class.java
private val BOXED_INT = Int::class.javaObjectType

private fun registry() {
    eq(1, FixtureAccess.schemaVersion())
    val keys = FixtureAccess.types().map { it.key() }
    eq(keys.sorted(), keys)
    eq(
        setOf(
            "fixture.Base", "fixture.Color", "fixture.Crate", "fixture.Defaults", "fixture.Depot\$Pallet", "fixture.Dial", "fixture.Excluding",
            "fixture.Generics", "fixture.Headers", "fixture.IntMeasure", "fixture.Keywords", "fixture.Nullables", "fixture.Outer\$Companion", "fixture.Outer\$Nested",
            "fixture.Outer\$Nested\$Deep", "fixture.Overloads", "fixture.Shape", "marker",
        ),
        keys.toSet(),
    )
    for (access in FixtureAccess.types()) {
        eq(true, FixtureAccess.find(access.key()) === access)
        // The default key is the binary name, so a `Class.forName` string migrates unchanged.
        if (access.key() != "marker") eq(access.key(), access.type().name)
    }
    eq(null, FixtureAccess.find("fixture.Missing"))
    eq(null, FixtureAccess.find("fixture.Outer"))
    eq(null, FixtureAccess.find("fixture.Outer.Nested"))
    fails<NoSuchElementException> { FixtureAccess.require("fixture.Missing") }
}

private fun defaults() {
    val access = type("fixture.Defaults")
    val constructor = access.constructor(STRING, INT, STRING, STRING)
    eq(listOf("name", "count", "label", "note"), constructor.parameters().map { it.name() })
    eq(listOf(false, false, false, true), constructor.parameters().map { it.isNullable })
    eq(listOf(false, true, true, true), constructor.parameters().map { it.isOptional })
    eq(1, access.constructors().size)

    // Every subset of defaults must behave as the direct Kotlin call that omits the same arguments.
    eq(Defaults("a", 5, "l", "n"), constructor.newInstance("a", 5, "l", "n"))
    eq(Defaults("a", label = "l", note = "n"), constructor.newInstance("a", DEFAULT, "l", "n"))
    eq(Defaults("a", 5, note = "n"), constructor.newInstance("a", 5, DEFAULT, "n"))
    eq(Defaults("a", note = "n"), constructor.newInstance("a", DEFAULT, DEFAULT, "n"))
    eq(Defaults("a", 5, "l"), constructor.newInstance("a", 5, "l", DEFAULT))
    eq(Defaults("a", label = "l"), constructor.newInstance("a", DEFAULT, "l", DEFAULT))
    eq(Defaults("a", 5), constructor.newInstance("a", 5, DEFAULT, DEFAULT))
    eq(Defaults("a"), constructor.newInstance("a", DEFAULT, DEFAULT, DEFAULT))
    // A default that reads earlier parameters is evaluated by the callee, not copied.
    eq("a#5", (constructor.newInstance("a", 5, DEFAULT, DEFAULT) as Defaults).label)
    eq(Defaults("a", 5, "l", null), constructor.newInstance("a", 5, "l", null))

    fails<IllegalArgumentException> { constructor.newInstance("a") }
    fails<IllegalArgumentException> { constructor.newInstance(DEFAULT, 5, "l", null) }
    fails<NullPointerException> { constructor.newInstance(null, 5, "l", null) }
    fails<NullPointerException> { constructor.newInstance("a", null, "l", null) }
    fails<ClassCastException> { constructor.newInstance("a", "five", "l", null) }
    fails<NoSuchElementException> { access.constructor(STRING) }
    fails<NoSuchElementException> { access.constructor(STRING, BOXED_INT, STRING, STRING) }

    val instance = Defaults("a")
    val describe = access.function("describe", STRING, STRING)
    eq(instance.describe(), describe.invoke(instance, DEFAULT, DEFAULT))
    eq(instance.describe(prefix = "["), describe.invoke(instance, "[", DEFAULT))
    eq(instance.describe(suffix = "]"), describe.invoke(instance, DEFAULT, "]"))
    eq(instance.describe("[", "]"), describe.invoke(instance, "[", "]"))
    fails<ClassCastException> { describe.invoke("not a Defaults", "[", "]") }
    // Compiler-synthesized members of a data class are not selected.
    eq(listOf("describe"), access.functions().map { it.name() })

    eq(listOf("count", "label", "name", "note"), access.properties().map { it.name() })
    val count = access.property("count")
    eq(INT, count.type())
    eq(false, count.isNullable)
    eq(false, count.isWritable)
    eq(3, count.get(instance))
    fails<UnsupportedOperationException> { count.set(instance, 4) }
    eq(true, access.property("note").isNullable)
    eq(null, access.objectInstance())
    eq(Defaults::class.java, access.type())
}

private fun nullables() {
    val access = type("fixture.Nullables")
    val constructor = access.constructor(STRING, STRING, BOXED_INT, Long::class.java)
    val instance = constructor.newInstance("req", null, null, 4L) as Nullables
    eq(null, instance.optional)
    eq(null, instance.boxed)
    eq(4L, instance.primitive)
    eq(7, (constructor.newInstance("req", "o", 7, 4L) as Nullables).boxed)
    fails<NullPointerException> { constructor.newInstance("req", null, null, null) }
    fails<NoSuchElementException> { access.constructor(STRING, STRING, INT, Long::class.java) }
    fails<NoSuchElementException> { access.constructor(STRING, STRING, BOXED_INT, Long::class.javaObjectType) }
    eq(listOf(false, true, true, false), constructor.parameters().map { it.isNullable })
    eq(Long::class.java, access.property("primitive").type())
    eq(BOXED_INT, access.property("boxed").type())

    val text = access.property("text")
    eq(true, text.isWritable)
    text.set(instance, "t")
    eq("t", instance.text)
    text.set(instance, null)
    eq(null, text.get(instance))
    fails<ClassCastException> { text.set(instance, 1) }

    val number = access.property("number")
    number.set(instance, 5)
    eq(5, instance.number)
    fails<NullPointerException> { number.set(instance, null) }
    fails<ClassCastException> { number.set(instance, "5") }
    fails<ClassCastException> { number.get("not a Nullables") }

    // A private setter stays private: the adapter is read-only instead of widening it.
    val locked = access.property("locked")
    eq(false, locked.isWritable)
    fails<UnsupportedOperationException> { locked.set(instance, "open") }
    eq("locked", locked.get(instance))
    eq(Unit, access.function("unlock", STRING).invoke(instance, "open"))
    eq("open", locked.get(instance))

    eq(false, access.property("size").isWritable)
    eq(3, access.property("size").get(instance))
    eq(null, access.function("echo", Any::class.java).invoke(instance, null))
    eq(-1, access.function("length", STRING).invoke(instance, null))
    fails<NullPointerException> { access.function("unlock", STRING).invoke(instance, null) }
    fails<IllegalArgumentException> { access.function("unlock", STRING).invoke(instance) }
}

private fun overloads() {
    val access = type("fixture.Overloads")
    eq(5, access.constructors().size)
    eq("none", (access.constructor().newInstance() as Overloads).chosen)
    eq("int", (access.constructor(INT).newInstance(1) as Overloads).chosen)
    eq("Int?", (access.constructor(BOXED_INT).newInstance(1) as Overloads).chosen)
    eq("Int?", (access.constructor(BOXED_INT).newInstance(null) as Overloads).chosen)
    eq("String", (access.constructor(STRING).newInstance("s") as Overloads).chosen)
    eq("CharSequence", (access.constructor(CharSequence::class.java).newInstance("s") as Overloads).chosen)
    fails<NoSuchElementException> { access.constructor(Any::class.java) }

    val instance = Overloads()
    fun pick(vararg types: Class<*>) = access.function("pick", *types)
    // The same runtime argument reaches a different overload only through the looked-up classes.
    eq("none", pick().invoke(instance))
    eq("int", pick(INT).invoke(instance, 1))
    eq("Int?", pick(BOXED_INT).invoke(instance, 1))
    eq("long", pick(Long::class.java).invoke(instance, 1L))
    eq("Number", pick(Number::class.java).invoke(instance, 1))
    eq("Any", pick(Any::class.java).invoke(instance, 1))
    eq("Any", pick(Any::class.java).invoke(instance, "s"))
    eq("String", pick(STRING).invoke(instance, "s"))
    eq("CharSequence", pick(CharSequence::class.java).invoke(instance, "s"))
    eq("String,int=7", pick(STRING, INT).invoke(instance, "s", DEFAULT))
    eq("String,int=2", pick(STRING, INT).invoke(instance, "s", 2))
    eq("IntArray", pick(IntArray::class.java).invoke(instance, intArrayOf(1)))
    eq("Array<Int>", pick(Array<Int>::class.java).invoke(instance, arrayOf(1)))
    fails<NoSuchElementException> { pick(Short::class.java) }
    fails<NoSuchElementException> { pick(STRING, BOXED_INT) }
    fails<ClassCastException> { pick(INT).invoke(instance, 1L) }
    eq(11, access.functions().count { it.name() == "pick" })
}

private fun nested() {
    val nested = type("fixture.Outer\$Nested")
    eq(Outer.Nested::class.java, nested.type())
    eq(3, (nested.constructor(INT).newInstance(3) as Outer.Nested).depth)

    val deep = type("fixture.Outer\$Nested\$Deep")
    val instance = deep.constructor(STRING).newInstance("t")
    eq("Outer.Nested.Deep(t)", deep.function("path").invoke(instance))

    val marker = type("marker")
    eq(true, marker.objectInstance() === Outer.Nested.Marker)
    eq(0, marker.constructors().size)
    eq("hi you", marker.function("greet", STRING).invoke(marker.objectInstance(), "you"))
    marker.property("hits").set(marker.objectInstance(), 2)
    eq(2, Outer.Nested.Marker.hits)
    eq("marker", marker.property("name").get(marker.objectInstance()))

    val companion = type("fixture.Outer\$Companion")
    eq(true, companion.objectInstance() === Outer.Companion)
    eq(4, companion.property("LIMIT").get(companion.objectInstance()))
    eq(false, companion.property("LIMIT").isWritable)
    eq(4, (companion.function("create").invoke(companion.objectInstance()) as Outer).id)
}

private fun generics() {
    val access = type("fixture.Generics")
    val function1 = Function1::class.java
    val constructor = access.constructor(List::class.java, Map::class.java, function1)
    val instance = constructor.newInstance(listOf("a"), mapOf("k" to null), { value: Int -> "v$value" }) as Generics
    eq(listOf("a"), instance.tags)
    eq("v3", instance.transform(3))
    eq(List::class.java, access.property("tags").type())
    eq(function1, access.property("transform").type())

    val matrix = access.property("matrix")
    eq(Array<IntArray>::class.java, matrix.type())
    matrix.set(instance, arrayOf(intArrayOf(1, 2)))
    eq(2, instance.matrix[0][1])

    val join = access.function("join", List::class.java, CharSequence::class.java)
    eq("a,b", join.invoke(instance, listOf("a", "b"), DEFAULT))
    eq("a|b", join.invoke(instance, listOf("a", "b"), "|"))
    eq(
        9,
        access.function("sum", IntArray::class.java, Array<Int>::class.java, Array<String>::class.java)
            .invoke(instance, intArrayOf(1, 2), arrayOf(3), arrayOf("x", "y", "z")),
    )
    val block: String.() -> Int = { length }
    eq(5, access.function("apply", function1, STRING).invoke(instance, block, "hello"))
    eq(
        4,
        access.function("count", MutableMap::class.java, List::class.java, Array<Array<String>>::class.java)
            .invoke(instance, mutableMapOf<String, Number>("a" to 1), listOf(1, "two"), arrayOf(arrayOf("g"))),
    )
    eq(0, access.function("compare", Comparable::class.java, STRING).invoke(instance, "a", "a"))
    eq("k", access.function("first", Map.Entry::class.java).invoke(instance, mapOf("k" to 1).entries.first()))
    eq(null, access.function("first", Map.Entry::class.java).invoke(instance, null))
    // Like reflection, the lookup is by erased class: an ArrayList parameter class is not List.
    fails<NoSuchElementException> { access.function("join", ArrayList::class.java, CharSequence::class.java) }
}

private fun factories() {
    eq(
        listOf(
            "fixture.Catalog.named(java.lang.String)",
            "fixture.Crate(java.lang.String,boolean)",
            "fixture.Product.Companion.free(java.lang.String)",
            "fixture.Product.Companion.of(java.lang.String,int)",
            "fixture.defaultProduct()",
            "fixture.hold(java.util.List)",
            "product(java.lang.String)",
            "product(java.lang.String,int)",
        ),
        FixtureAccess.factories().map { factory -> factory.key() + factory.parameters().joinToString(",", "(", ")") { it.type().typeName } },
    )
    val of = FixtureAccess.factory("fixture.Product.Companion.of", STRING, INT)
    eq(1, (of.create("p", DEFAULT) as Product).price)
    eq(6, (of.create("p", 6) as Product).price)
    eq(0, (FixtureAccess.factory("fixture.Product.Companion.free", STRING).create("p") as Product).price)
    eq(3, (FixtureAccess.factory("product", STRING).create("a=3") as Product).price)
    eq(8, (FixtureAccess.factory("product", STRING, INT).create("a", 8) as Product).price)
    eq("default", (FixtureAccess.factory("fixture.defaultProduct").create() as Product).name)
    eq(null, FixtureAccess.factory("fixture.hold", List::class.java).create(emptyList<Product>()))
    val held = FixtureAccess.factory("fixture.hold", List::class.java).create(listOf(Product.of("h"))) as Holder<*>
    eq("h", ((held.value as List<*>).single() as Product).name)
    eq(null, FixtureAccess.factory("fixture.Catalog.named", STRING).create(null))
    eq(9, (FixtureAccess.factory("fixture.Catalog.named", STRING).create("n") as Product).price)
    eq(Catalog.named("n")!!.name, (FixtureAccess.factory("fixture.Catalog.named", STRING).create("n") as Product).name)
    fails<NoSuchElementException> { FixtureAccess.factory("product", INT) }
    fails<NoSuchElementException> { FixtureAccess.factory("fixture.Product.Companion.parse", STRING) }
    fails<ClassCastException> { of.create(1, 1) }
}

private fun kinds() {
    val shape = type("fixture.Shape")
    eq(0, shape.constructors().size)
    eq(4, shape.property("sides").get(Square()))
    eq(4.0, shape.function("area", Double::class.java).invoke(Square(), 2.0))

    val color = type("fixture.Color")
    eq(0, color.constructors().size)
    eq(null, color.objectInstance())
    eq(listOf("hex"), color.properties().map { it.name() })
    eq("f00", color.property("hex").get(Color.RED))
    eq(false, color.function("dark").invoke(Color.GREEN))

    // An abstract class has no callable constructor; its members dispatch virtually.
    val base = type("fixture.Base")
    eq(0, base.constructors().size)
    eq("derived", base.function("kind").invoke(Derived()))
    eq("derived5", base.function("label").invoke(Derived()))
    eq(5, base.property("id").get(Derived()))

    val excluding = type("fixture.Excluding")
    eq(1, excluding.constructors().size)
    eq(listOf("kept"), excluding.properties().map { it.name() })
    eq(listOf("toString", "visible"), excluding.functions().map { it.name() })
    val instance = excluding.constructor(INT).newInstance(2) as Excluding
    eq("Excluding(2)", excluding.function("toString").invoke(instance))
    fails<NoSuchElementException> { excluding.constructor(STRING) }
    fails<NoSuchElementException> { excluding.property("skipped") }
    fails<NoSuchElementException> { excluding.property("hidden") }
    fails<NoSuchElementException> { excluding.function("secret") }

    val keywords = type("fixture.Keywords")
    val keyword = keywords.constructor(INT).newInstance(1) as Keywords
    eq(1, keywords.property("in").get(keyword))
    keywords.property("object").set(keyword, "x")
    eq("x", keyword.`object`)
    eq("1:1:c", keywords.function("fun", INT, STRING).invoke(keyword, DEFAULT, DEFAULT))
    eq("1:2:k", keywords.function("fun", INT, STRING).invoke(keyword, 2, "k"))

    // The type alias and the supertype live in another, unannotated file.
    val dial = type("fixture.Dial")
    eq("l", (dial.constructor(INT, STRING).newInstance(3, "l") as Dial).label)
    eq(INT, dial.property("level").type())

    // Members that follow a call of a function named `context` are ordinary members.
    val headers = type("fixture.Headers")
    eq(listOf("after", "annotated"), headers.functions().map { it.name() })
    eq(1, headers.function("after").invoke(Headers()))
    eq(2, headers.function("annotated").invoke(Headers()))
}

private fun overrides() {
    val access = type("fixture.IntMeasure")
    val instance = access.constructor(INT, INT).newInstance(1, 2) as IntMeasure
    // What `getValue()` returns once it overrides `T getValue()`; `plain` shows the usual case.
    eq(BOXED_INT, access.property("value").type())
    eq(BOXED_INT, access.property("latest").type())
    eq(INT, access.property("plain").type())
    eq(false, access.property("value").isNullable)
    eq(1, access.property("value").get(instance))
    access.property("latest").set(instance, 5)
    eq(5, instance.latest)
    fails<NullPointerException> { access.property("latest").set(instance, null) }
}

/**
 * Names that need care in generated source: a keyword as registry name, a class name that is no
 * plain identifier, and root packages named like the adapters' own parameters and properties.
 * That the sources compile is most of the proof; the calls show they reach the right declarations.
 */
private fun names() {
    val registry: AccessRegistry = names.generated.`object`
    eq(listOf("arguments.model.Scoped", "arguments.model.scoped-dto", "types.Registry"), registry.types().map { it.key() })
    val scoped = registry.require("arguments.model.Scoped")
    val instance = scoped.constructor(constructors.Part::class.java, properties.Part::class.java)
        .newInstance(constructors.Part(), DEFAULT) as arguments.model.Scoped
    eq("default", instance.property.name)
    val join = scoped.function("join", functions.Part::class.java, receiver.Part::class.java, value.Part::class.java, key.Part::class.java)
    eq("constructors+default+functions+receiver+value+key", join.invoke(instance, functions.Part(), receiver.Part(), value.Part(), key.Part()))
    scoped.property("parameter").set(instance, parameters.Part())
    eq("parameters", instance.parameter?.name)
    val dto = registry.require("arguments.model.scoped-dto")
    eq(7, (dto.constructor(INT).newInstance(7) as arguments.model.`scoped-dto`).id)
    eq(true, registry.require("types.Registry").objectInstance() === types.Registry)
    eq("made", (registry.factory("factories.make", STRING).create(DEFAULT) as constructors.Part).name)
}

/** A callable of the other kind with the same name must never be the one a generated call reaches. */
private fun rivals() {
    val crate = type("fixture.Crate").constructor(INT, STRING)
    eq("constructor", (crate.newInstance(3, DEFAULT) as Crate).origin)
    eq("given", (crate.newInstance(3, "given") as Crate).origin)
    val function = FixtureAccess.factory("fixture.Crate", STRING, Boolean::class.java)
    eq("function, sealed=false", (function.create("ab", DEFAULT) as Crate).origin)
    eq("function, sealed=true", (function.create("ab", true) as Crate).origin)
    eq(2, (function.create("ab", DEFAULT) as Crate).size)
    // The direct calls the adapters stand for, to show the fixture really has the rivals.
    eq("companion invoke", Crate.invoke(3).origin)
    eq("object function", Depot.run { Pallet(3) }.origin)
    val pallet = type("fixture.Depot\$Pallet").constructor(INT, STRING)
    eq("constructor", (pallet.newInstance(3, DEFAULT) as Depot.Pallet).origin)
}

/** Lookup classes are exact when `java.lang.reflect` finds a public member under the same ones. */
private fun reflectionParity() {
    for (access in FixtureAccess.types()) {
        val clazz = access.type()
        for (constructor in access.constructors()) {
            val found = clazz.getConstructor(*constructor.parameters().map { it.type() }.toTypedArray())
            eq(true, Modifier.isPublic(found.modifiers) && !found.isSynthetic)
        }
        for (function in access.functions()) {
            val found = clazz.getMethod(function.name(), *function.parameters().map { it.type() }.toTypedArray())
            eq(true, Modifier.isPublic(found.modifiers))
        }
        for (property in access.properties()) {
            val name = property.name()
            val getter = "get" + name.replaceFirstChar { it.uppercaseChar() }
            val jvmType = clazz.methods.firstOrNull { it.name == getter && it.parameterCount == 0 && !it.isBridge }?.returnType
                // A const val has no getter; its field lives in the class enclosing the companion.
                ?: (clazz.enclosingClass ?: clazz).getField(name).type
            eq(jvmType, property.type())
        }
        if (access.key() !in setOf("fixture.Excluding", "fixture.Base")) {
            eq(clazz.constructors.count { !it.isSynthetic }, access.constructors().size)
        }
    }
    val factoryOwners = mapOf(
        "fixture.Catalog.named" to (Catalog::class.java to "named"),
        "fixture.Crate" to (Class.forName("fixture.RivalsKt") to "Crate"),
        "fixture.Product.Companion.free" to (Product.Companion::class.java to "free"),
        "fixture.Product.Companion.of" to (Product.Companion::class.java to "of"),
        "fixture.defaultProduct" to (Class.forName("fixture.FactoriesKt") to "defaultProduct"),
        "fixture.hold" to (Class.forName("fixture.FactoriesKt") to "hold"),
        "product" to (Product.Companion::class.java to "parse"),
    )
    for (factory in FixtureAccess.factories()) {
        val (owner, name) = factoryOwners.getValue(factory.key())
        eq(true, Modifier.isPublic(owner.getMethod(name, *factory.parameters().map { it.type() }.toTypedArray()).modifiers))
    }
}

private fun javaCaller() {
    eq("[java:3:java#3:null>", JavaCaller.describeDefaults())
    eq(12, JavaCaller.productPrice())
}

// ---- generated reachability metadata ---------------------------------------------------------

/** Just enough JSON for the two generated files; a test-only parser is no dependency to justify. */
private class Json(private val text: String) {
    private var index = 0

    fun parse(): Any? = value().also {
        blank()
        if (index != text.length) throw AssertionError("Trailing JSON at $index")
    }

    private fun blank() {
        while (index < text.length && text[index].isWhitespace()) index++
    }

    private fun expect(char: Char) {
        blank()
        if (text[index] != char) throw AssertionError("Expected '$char' at $index")
        index++
    }

    private fun value(): Any? {
        blank()
        return when (text[index]) {
            '{' -> {
                index++
                val result = LinkedHashMap<String, Any?>()
                blank()
                if (text[index] == '}') index++ else while (true) {
                    val key = value() as String
                    expect(':')
                    if (result.put(key, value()) != null) throw AssertionError("Duplicate key $key")
                    blank()
                    if (text[index++] == '}') break
                }
                result
            }
            '[' -> {
                index++
                val result = ArrayList<Any?>()
                blank()
                if (text[index] == ']') index++ else while (true) {
                    result += value()
                    blank()
                    if (text[index++] == ']') break
                }
                result
            }
            '"' -> {
                val end = text.indexOf('"', index + 1)
                if (text.substring(index, end).contains('\\')) throw AssertionError("Escapes are not expected in fixtures")
                text.substring(index + 1, end).also { index = end + 1 }
            }
            'n' -> null.also { index += 4 }
            else -> {
                val start = index
                while (text[index].isDigit()) index++
                text.substring(start, index).toInt()
            }
        }
    }
}

private fun resource(name: String): String {
    val path = "META-INF/native-image/fixture.group/fixture-module/access-codegen/$name"
    return checkNotNull(Thread.currentThread().contextClassLoader.getResource(path)) { "Missing $path" }.readText()
}

private fun jvmClass(name: String): Class<*> = when {
    name.endsWith("[]") -> jvmClass(name.removeSuffix("[]")).arrayType()
    else -> when (name) {
        "boolean" -> Boolean::class.java
        "char" -> Char::class.java
        "int" -> Int::class.java
        "long" -> Long::class.java
        "double" -> Double::class.java
        else -> Class.forName(name)
    }
}

@Suppress("UNCHECKED_CAST")
private fun metadata() {
    val metadata = Json(resource("reachability-metadata.json")).parse() as Map<String, Any?>
    eq(setOf("reflection"), metadata.keys)
    val entries = metadata.getValue("reflection") as List<Map<String, Any?>>
    eq(
        listOf(
            "fixture.keep.IntSink", "fixture.keep.Legacy", "fixture.keep.Legacy\$Hooks", "fixture.keep.Legacy\$Listener",
            "fixture.keep.Legacy\$Part", "fixture.keep.LegacyHooks", "fixture.keep.LegacyParts", "fixture.keep.Level",
            "fixture.keep.Limits", "fixture.keep.Table\$Row", "fixture.keep.Tag",
        ),
        entries.map { it.getValue("type") },
    )
    val registered = HashSet<String>()
    for (entry in entries) {
        // Exact members only: no allDeclared*/allPublic* switch may ever appear.
        eq(true, setOf("type", "methods", "fields").containsAll(entry.keys))
        val typeName = entry.getValue("type") as String
        val clazz = Class.forName(typeName)
        registered += "$typeName|type|null"
        for (method in entry["methods"] as List<Map<String, Any?>>? ?: emptyList()) {
            eq(setOf("name", "parameterTypes"), method.keys)
            val name = method.getValue("name") as String
            val parameterNames = method.getValue("parameterTypes") as List<String>
            val parameterTypes = parameterNames.map(::jvmClass).toTypedArray()
            // Throws when the entry names a member the compiler did not emit.
            if (name == "<init>") clazz.getDeclaredConstructor(*parameterTypes) else clazz.getDeclaredMethod(name, *parameterTypes)
            registered += "$typeName|invoke|$name${parameterNames.joinToString(",", "(", ")")}"
        }
        for (field in entry["fields"] as List<Map<String, Any?>>? ?: emptyList()) {
            eq(setOf("name"), field.keys)
            clazz.getDeclaredField(field.getValue("name") as String)
            registered += "$typeName|field|${field.getValue("name")}"
        }
    }

    val provenance = Json(resource("reachability-provenance.json")).parse() as Map<String, Any?>
    eq(listOf("schema", "owner", "generator", "rules"), provenance.keys.toList())
    eq(1, provenance["schema"])
    eq("generated", provenance["owner"])
    eq("access-codegen 1", provenance["generator"])
    val rules = provenance.getValue("rules") as List<Map<String, Any?>>
    eq(30, rules.size)
    val explained = HashSet<String>()
    for (rule in rules) {
        eq(listOf("type", "member", "access", "rationale", "source"), rule.keys.toList())
        eq(true, (rule.getValue("rationale") as String).isNotBlank())
        eq(true, rule["source"] in setOf("Legacy.kt", "Hooks.kt", "Owners.kt", "Parts.kt"))
        explained += "${rule["type"]}|${rule["access"]}|${rule["member"]}"
        // A member rule also accounts for the type entry that carries it.
        explained += "${rule["type"]}|type|null"
    }
    // Minimal and fully attributed: every entry has a rule, and every rule produced an entry.
    eq(registered, explained)
    eq(false, registered.any { it.contains("untouched") })
    eq(true, "fixture.keep.Legacy|invoke|handle(java.lang.String,java.lang.String[],int[],fixture.keep.Legacy\$Part)" in registered)
    eq(true, "fixture.keep.Legacy|invoke|handle(int,java.lang.Integer)" in registered)
    eq(true, "fixture.keep.Legacy|invoke|generic(java.lang.Number,java.util.List,java.util.Map)" in registered)
    eq(true, "fixture.keep.Legacy|invoke|setState(long)" in registered)
    eq(true, "fixture.keep.LegacyHooks|field|topLevelFlag" in registered)
    // Shapes whose JVM member is not the Kotlin signature KSP derives its descriptor from.
    eq(true, "fixture.keep.Table\$Row|invoke|<init>(fixture.keep.Table,int,java.lang.String)" in registered)
    eq(true, "fixture.keep.IntSink|invoke|put(int)" in registered)
    eq(true, "fixture.keep.IntSink|invoke|setLast(int)" in registered)
    eq(true, "fixture.keep.IntSink|invoke|getLast()" in registered)
    eq(true, "fixture.keep.Limits|invoke|renamed()" in registered)
    eq(true, "fixture.keep.Tag|invoke|label()" in registered)
    eq(true, "fixture.keep.LegacyParts|field|PART_LIMIT" in registered)
}

/**
 * The adapters must be ordinary bytecode: a class cannot call reflection or method handles
 * without naming their classes in its constant pool.
 */
private fun generatedBytecode(classes: File) {
    val forbidden = listOf("java/lang/reflect/", "java/lang/invoke/", "kotlin/reflect/", "forName")
    val generated = listOf("fixture/generated", "names/generated")
        .flatMap { classes.resolve(it).listFiles { file -> file.extension == "class" }!!.sortedBy { file -> file.name } }
    eq(true, generated.size > 30)
    for (file in generated) {
        val text = String(file.readBytes(), Charsets.ISO_8859_1)
        for (token in forbidden) {
            checks++
            if (text.contains(token)) throw AssertionError("${file.name} links $token")
        }
    }
}

// ---- kept reflection, as a strict Native Image has to honour it ------------------------------

private fun show(label: String, value: Any?) {
    checks++
    println("$label=$value")
}

/**
 * Reaches every member the metadata fixture keeps, the way the code behind such an annotation
 * would: through names that only exist at run time, so that neither the compiler nor the image
 * builder can resolve a lookup ahead of time and register it on its own.
 *
 * @param prefix `fixture.keep.`, from the command line
 */
private fun keptReflection(prefix: String) {
    fun load(name: String): Class<*> = Class.forName(prefix + name)
    val legacy = load("Legacy")
    val part = load("Legacy\$Part")
    val full = legacy.getDeclaredConstructor(STRING, INT).newInstance("n", 3)
    show("Legacy()", (legacy.getDeclaredConstructor().newInstance() as Legacy).name.length)
    show("Legacy.getState", legacy.getMethod("getState").invoke(full))
    legacy.getMethod("setState", Long::class.java).invoke(full, 9L)
    show("Legacy.state", legacy.getDeclaredField("state").apply { isAccessible = true }.get(full))
    show(
        "Legacy.handle/4",
        legacy.getMethod("handle", STRING, Array<String>::class.java, IntArray::class.java, part).invoke(full, "e", arrayOf<String>(), intArrayOf(), null),
    )
    show("Legacy.handle/2", legacy.getMethod("handle", INT, BOXED_INT).invoke(full, 1, 1))
    show("Legacy.hook", legacy.getDeclaredMethod("hook", INT).apply { isAccessible = true }.invoke(full, 1))
    show("Legacy.generic", legacy.getMethod("generic", Number::class.java, List::class.java, Map::class.java).invoke(full, 1, listOf(2), mapOf<String, Int>()))
    val raw = Legacy.Part()
    part.getField("raw").setInt(raw, 5)
    show("Part.raw", raw.raw)
    show("Hooks.install", load("Legacy\$Hooks").getMethod("install", legacy, List::class.java).invoke(Legacy.Hooks, full, listOf(raw)))
    show("Listener", load("Legacy\$Listener").name)
    val hooks = load("LegacyHooks")
    show("topLevelHook", hooks.getMethod("topLevelHook", Double::class.java, Boolean::class.java).invoke(null, 2.5, true))
    hooks.getDeclaredField("topLevelFlag").apply { isAccessible = true }.setBoolean(null, true)
    show("topLevelFlag", topLevelFlag)

    // Table itself is not kept, so it is named in code; its inner class is looked up.
    val row = load("Table\$Row")
    val made = row.getDeclaredConstructor(Table::class.java, INT, STRING).newInstance(Table(), 2, null)
    show("Row.render", row.getMethod("render").invoke(made))
    val level = load("Level")
    show("Level.getWeight", level.getMethod("getWeight").invoke(Level.HIGH))
    show("Level.twice", level.getMethod("twice").invoke(Level.HIGH))
    show("Tag.label", load("Tag").getMethod("label").invoke(Tag(label = "direct")))
    val limits = load("Limits")
    show("Limits.MAX", limits.getField("MAX").get(null))
    show("Limits.renamed", limits.getMethod("renamed").invoke(Limits))
    val sink = load("IntSink")
    val target = IntSink()
    sink.getMethod("put", INT).invoke(target, 4)
    show("IntSink.put", target.last)
    sink.getMethod("setLast", INT).invoke(target, 6)
    show("IntSink.getLast", sink.getMethod("getLast").invoke(target))
    val callback: suspend (Int) -> String = { it.toString() }
    val wide = sink.getMethod(
        "wide", Function2::class.java, Void::class.java, Map.Entry::class.java, Array<Array<IntArray>>::class.java, Char::class.java,
    )
    show("IntSink.wide", wide.invoke(target, callback, null, mapOf("k" to 1).entries.first(), arrayOf(arrayOf(intArrayOf(1))), 'a'))
    val parts = load("LegacyParts")
    parts.getMethod("setPartState", INT).invoke(null, 5)
    show("partState", parts.getMethod("getPartState").invoke(null))
    show("partEntry", parts.getMethod("partEntry", INT).invoke(null, 1))
    show("PART_LIMIT", parts.getField("PART_LIMIT").get(null))
}

/**
 * The counterpart: a member of a kept type that has no entry of its own. The JVM calls it; a
 * strict Native Image has to end the run as a missing registration instead.
 */
private fun unregistered(prefix: String, method: String) {
    val legacy = Class.forName(prefix + "Legacy")
    // A kept type answers queries for all its members; calling one needs that member's entry.
    val found = legacy.getMethod(method)
    println("found=${found.name}")
    println("invoked=${found.invoke(legacy.getDeclaredConstructor().newInstance())}")
}

/** Everything that has to behave alike on the JVM and in a strict Native Image. */
private fun portable(keepPrefix: String) {
    registry()
    defaults()
    nullables()
    overloads()
    nested()
    generics()
    factories()
    kinds()
    rivals()
    names()
    overrides()
    javaCaller()
    println("adapters=$checks")
    keptReflection(keepPrefix)
}

/**
 * `all <classes directory>` is the test; `portable <keep package prefix>` and
 * `unregistered <keep package prefix> <method>` are the two runs of the Native Image smoke.
 */
fun main(arguments: Array<String>) {
    when (arguments[0]) {
        "portable" -> {
            portable(arguments[1])
            println("PASS: $checks portable adapter and kept reflection checks")
        }
        "unregistered" -> unregistered(arguments[1], arguments[2])
        else -> {
            portable("fixture.keep.")
            reflectionParity()
            metadata()
            generatedBytecode(File(arguments[1]))
            println("PASS: $checks generated adapter and metadata checks")
        }
    }
}
