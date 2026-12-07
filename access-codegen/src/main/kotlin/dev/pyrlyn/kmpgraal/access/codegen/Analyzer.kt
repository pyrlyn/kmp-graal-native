package dev.pyrlyn.kmpgraal.access.codegen

import com.google.devtools.ksp.KspExperimental
import com.google.devtools.ksp.containingFile
import com.google.devtools.ksp.getAllSuperTypes
import com.google.devtools.ksp.getConstructors
import com.google.devtools.ksp.getDeclaredFunctions
import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.getFunctionDeclarationsByName
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.isConstructor
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.AnnotationUseSiteTarget
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSNode
import com.google.devtools.ksp.symbol.KSPropertyAccessor
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSPropertyGetter
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeAlias
import com.google.devtools.ksp.symbol.KSValueParameter
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Origin
import com.google.devtools.ksp.symbol.Visibility

internal const val ACCESS_PACKAGE = "dev.pyrlyn.kmpgraal.access"
private const val STATIC_ACCESS = "$ACCESS_PACKAGE.StaticAccess"
private const val ACCESS_EXCLUDE = "$ACCESS_PACKAGE.AccessExclude"
private const val ACCESS_FACTORY = "$ACCESS_PACKAGE.AccessFactory"
private const val KEEP_REFLECTION = "$ACCESS_PACKAGE.KeepReflection"
private val ANNOTATIONS = listOf(STATIC_ACCESS, ACCESS_FACTORY, ACCESS_EXCLUDE, KEEP_REFLECTION)
private const val COMPOSABLE = "androidx.compose.runtime.Composable"
private const val VALUE_CLASS_MEMBER =
    "a value class is replaced by its underlying value on the JVM, and its members compile to static methods with mangled names"

/**
 * Reads the annotated declarations of one compilation into the generator model. Every declaration
 * is either modelled exactly or refused with a diagnostic; nothing is dropped quietly.
 */
@OptIn(KspExperimental::class)
internal class Analyzer(private val resolver: Resolver, private val diagnostics: Diagnostics) {
    private val types = TypeMapper(diagnostics)
    private val text = SourceText()

    fun analyze(): Analysis {
        val typeModels = annotated(STATIC_ACCESS).mapNotNull(::staticAccess)
        val factories = annotated(ACCESS_FACTORY).mapNotNull(::factory)
        for (symbol in annotated(ACCESS_EXCLUDE)) {
            if (!excludesSelectableMember(symbol)) {
                diagnostics.error(
                    Reason.MISPLACED_EXCLUDE, symbol, describe(symbol),
                    "@AccessExclude only applies to a public constructor, property or function declared directly in a @StaticAccess class",
                )
            }
        }
        val keepRules = annotated(KEEP_REFLECTION).flatMap(::keepRules)
        reportDuplicates(typeModels, factories)
        for (annotation in ANNOTATIONS) reportInvisibleUses(annotation)
        return Analysis(
            typeModels.sortedBy { it.key },
            factories.sortedWith(compareBy({ it.key }, { it.callable.signature })),
            keepRules.sortedWith(compareBy({ it.type }, { it.access }, { it.member ?: "" }, { it.parameterTypes?.joinToString(",") ?: "" })),
        )
    }

    /** For rounds after the first, in which every annotated declaration is one that came too late. */
    fun refuseGeneratedSources() {
        for (annotation in ANNOTATIONS) {
            for (symbol in annotated(annotation)) {
                val at = position(symbol)
                diagnostics.error(
                    Reason.GENERATED_SOURCE, at, describe(at),
                    "@${annotation.substringAfterLast('.')} is on a declaration that another processor generated after access-codegen had run",
                )
            }
        }
    }

    /**
     * KSP shows no declaration inside the body of an enum entry or of an anonymous object, in
     * depth or not. An annotation there would be dropped without a word, so a file must not use
     * an annotation more often than KSP reports it there. Counted by file: KSP places a use-site
     * annotation such as `@get:` on the line of its property, not on its own.
     */
    private fun reportInvisibleUses(annotation: String) {
        val simpleName = annotation.substringAfterLast('.')
        val seen = HashMap<String, Int>()
        for (symbol in annotated(annotation)) {
            val file = position(symbol).containingFile ?: continue
            seen.merge(file.filePath, symbol.annotations.count { it.isNamed(annotation) }, Int::plus)
        }
        for (file in resolver.getAllFiles().filter { it.origin == Origin.KOTLIN }) {
            val written = text.annotationUses(file.filePath, simpleName)
            val missing = written - (seen[file.filePath] ?: 0)
            if (missing > 0) {
                diagnostics.error(
                    Reason.INVISIBLE_ANNOTATION, file, file.fileName,
                    "$missing of the $written uses of @$simpleName are in places KSP does not show to processors, " +
                        "such as the body of an enum entry or of an anonymous object; move those declarations to a named class",
                )
            }
        }
    }

    /** In depth: KSP otherwise leaves out local declarations, and an annotated one would be skipped silently. */
    private fun annotated(annotation: String): List<KSAnnotated> =
        resolver.getSymbolsWithAnnotation(annotation, inDepth = true).toList()

    // ---- @StaticAccess ----------------------------------------------------------------------

    private fun staticAccess(symbol: KSAnnotated): TypeModel? {
        val annotation = symbol.annotation(STATIC_ACCESS)
        if (symbol !is KSClassDeclaration) {
            diagnostics.error(Reason.UNSUPPORTED_TARGET, symbol, describe(symbol), "@StaticAccess applies to classes, interfaces, enums and objects")
            return null
        }
        val subject = symbol.qualifiedName?.asString() ?: symbol.simpleName.asString()
        val file = symbol.containingFile
        var supported = true
        fun refuse(reason: String, problem: String) {
            diagnostics.error(reason, symbol, subject, problem)
            supported = false
        }
        if (symbol.origin != Origin.KOTLIN || file == null) {
            refuse(Reason.UNSUPPORTED_TARGET, "only Kotlin source declarations of this compilation get an adapter; call Java classes directly")
            return null
        }
        if (symbol.classKind == ClassKind.ANNOTATION_CLASS) refuse(Reason.UNSUPPORTED_TARGET, "an annotation class has no instances to access")
        if (symbol.isLocal()) {
            refuse(Reason.LOCAL_DECLARATION, "a local class has no stable name")
            return null
        }
        if (symbol.packageName.asString().isEmpty()) {
            refuse(Reason.DEFAULT_PACKAGE, "the class is in the root package, which generated code in a named package cannot reference")
        }
        if (Modifier.INNER in symbol.modifiers) refuse(Reason.INNER_CLASS, "an inner class needs an instance of its outer class")
        if (symbol.isValueClass()) refuse(Reason.VALUE_CLASS, "a value class is replaced by its underlying type in JVM signatures")
        if (symbol.typeParameters.isNotEmpty()) {
            refuse(Reason.TYPE_PARAMETERS, "a generic class has no single exact typed call; expose a non-generic @AccessFactory function instead")
        }
        if (Modifier.EXPECT in symbol.modifiers || Modifier.ACTUAL in symbol.modifiers) {
            refuse(Reason.EXPECT_ACTUAL, "default values of an expect/actual declaration live on the expect side and are not visible exactly")
        }
        if (!symbol.isEffectivelyPublic()) refuse(Reason.NOT_PUBLIC, "the class or an enclosing class is not public; an adapter would widen its visibility")
        symbol.notCallableReason()?.let { refuse(Reason.NOT_CALLABLE, it) }
        if (!supported) return null

        val source = kotlinQualifiedName(symbol.qualifiedName!!.asString())
        val instantiable = symbol.classKind == ClassKind.CLASS &&
            Modifier.ABSTRACT !in symbol.modifiers && Modifier.SEALED !in symbol.modifiers
        // A top-level function may carry the class name; nothing else is found by a qualified
        // constructor call before the class itself (functions of an enclosing object or companion,
        // and a companion `invoke`, lose to the nested class whatever their parameters).
        val constructorRivals = Rivals(
            symbol.getConstructors() +
                if (symbol.parentDeclaration == null) resolver.getFunctionDeclarationsByName(symbol.qualifiedName!!, includeTopLevel = true) else emptySequence(),
        )
        val constructors = if (!instantiable) emptyList() else symbol.getConstructors()
            .filter { selected(it) }
            .map { callable(it, "<init>", "$subject constructor", constructorRivals) }.toList()
        val properties = symbol.getDeclaredProperties()
            .filter { it.origin == Origin.KOTLIN && selected(it) }
            .map { property(it, "$subject.${it.simpleName.asString()}") }.toList()
        val functions = symbol.getDeclaredFunctions()
            .filter { it.origin == Origin.KOTLIN && !it.isConstructor() && selected(it) }
            .map { function ->
                val name = function.simpleName.asString()
                // `receiver.name(...)` also finds the constructors of an inner class of that name.
                val inner = (sequenceOf(symbol) + symbol.getAllSuperTypes().map { it.declaration }.filterIsInstance<KSClassDeclaration>())
                    .flatMap { it.declarations }.filterIsInstance<KSClassDeclaration>()
                    .filter { Modifier.INNER in it.modifiers && it.simpleName.asString() == name }
                    .flatMap { it.getConstructors() }
                callable(function, name, "$subject.$name", Rivals(symbol.getAllFunctions().filter { it.simpleName.asString() == name }, inner))
            }.toList()
        if (constructors.any { it == null } || properties.any { it == null } || functions.any { it == null }) return null

        val functionModels = functions.filterNotNull().sortedWith(compareBy({ it.name }, { it.signature }))
        for (group in functionModels.groupBy { it.name to it.signature }.values) {
            if (group.size > 1) {
                refuse(
                    Reason.AMBIGUOUS_OVERLOAD,
                    "functions ${group.first().name}(${group.first().signature}) differ only by @JvmName and cannot be looked up exactly",
                )
            }
        }
        if (!supported) return null
        val key = (annotation.argument("key") as? String).orEmpty().ifEmpty { symbol.binaryName() }
        return TypeModel(
            key, source, symbol.binaryName(), symbol.classKind == ClassKind.OBJECT,
            constructors.filterNotNull().sortedBy { it.signature },
            properties.filterNotNull().sortedBy { it.name },
            functionModels, file,
        )
    }

    /** Public members are selected; an `@AccessExclude` one is left out on the user's explicit word. */
    private fun selected(member: KSDeclaration): Boolean =
        member.getVisibility() == Visibility.PUBLIC && member.annotations.none { it.isNamed(ACCESS_EXCLUDE) }

    /** Whether an `@AccessExclude` use sits on a member that [selected] would otherwise pick. */
    private fun excludesSelectableMember(symbol: KSAnnotated): Boolean {
        if (symbol !is KSFunctionDeclaration && symbol !is KSPropertyDeclaration) return false
        val owner = (symbol as KSDeclaration).parentDeclaration as? KSClassDeclaration ?: return false
        return symbol.getVisibility() == Visibility.PUBLIC && owner.annotations.any { it.isNamed(STATIC_ACCESS) }
    }

    /**
     * What else Kotlin could resolve the generated call to; the callable itself may be included.
     *
     * @property overloads same-named callables of either kind that compete on equal terms: one wins
     *     only where it fits the arguments with fewer defaults
     * @property shadowing constructors Kotlin looks up before the function, so that they win
     *     wherever they accept the arguments at all
     */
    private class Rivals(
        val overloads: Sequence<KSFunctionDeclaration>,
        val shadowing: Sequence<KSFunctionDeclaration> = emptySequence(),
    )

    private fun callable(function: KSFunctionDeclaration, name: String, subject: String, rivals: Rivals): CallableModel? {
        var supported = true
        fun refuse(reason: String, problem: String) {
            diagnostics.error(reason, function, subject, problem)
            supported = false
        }
        if (function.typeParameters.isNotEmpty()) refuse(Reason.TYPE_PARAMETERS, "a generic function has no single exact typed call")
        if (Modifier.SUSPEND in function.modifiers) refuse(Reason.SUSPEND, "a suspend function needs a coroutine, not a plain call")
        if (function.extensionReceiver != null) refuse(Reason.EXTENSION_RECEIVER, "an extension receiver is not an ordinary argument")
        if (function.hasContextParameters()) refuse(Reason.CONTEXT_PARAMETERS, "context parameters are resolved implicitly at the call site")
        if (Modifier.EXPECT in function.modifiers || Modifier.ACTUAL in function.modifiers) {
            refuse(Reason.EXPECT_ACTUAL, "default values of an expect/actual declaration live on the expect side and are not visible exactly")
        }
        if (function.annotations.any { it.isNamed(COMPOSABLE) }) {
            refuse(Reason.COMPOSABLE, "the Compose compiler changes the signature of a @Composable function")
        }
        function.notCallableReason()?.let { refuse(Reason.NOT_CALLABLE, it) }
        // The adapter would hand out the box where the JVM method returns the underlying value,
        // and under the Kotlin name where the method of a class has a mangled one. Parameters
        // and properties of such a type are refused for the same reason.
        function.returnType?.resolve()?.takeUnless { function.isConstructor() }?.valueClass()?.let {
            refuse(Reason.VALUE_CLASS, "it returns the value class ${it.qualifiedName?.asString()}, which the JVM method replaces by its underlying type")
        }

        val descriptors = resolver.mapToJvmSignature(function)?.let(JvmDescriptors::parameters)
        // KSP builds the descriptor from the Kotlin parameter list alone, so the sizes agree today
        // whatever the JVM method takes; the hidden-parameter shapes are the refusals above. The
        // comparison only guards the indexing below against a KSP that starts to report them.
        if (descriptors == null || descriptors.size != function.parameters.size) {
            if (supported) refuse(Reason.JVM_SIGNATURE, "KSP reports no JVM signature with one parameter per Kotlin parameter")
            return null
        }
        val parameters = function.parameters.mapIndexed { index, parameter ->
            val parameterName = parameter.name?.asString()
            val parameterSubject = "$subject parameter ${parameterName ?: index}"
            when {
                parameterName == null -> {
                    diagnostics.error(Reason.UNSUPPORTED_TYPE, function, parameterSubject, "the parameter has no name to pass it by")
                    null
                }
                parameter.isVararg -> {
                    diagnostics.error(
                        Reason.VARARG, function, parameterSubject,
                        "a vararg call spreads a copy of the array, and KSP does not report the array type of the JVM parameter",
                    )
                    null
                }
                else -> types.map(parameter.type.resolve(), descriptors[index], function, parameterSubject)
                    ?.let { ParameterModel(parameterName, it, parameter.hasDefault) }
            }
        }
        if (parameters.any { it == null }) return null
        if (parameters.count { it!!.optional } > MAX_OPTIONAL_PARAMETERS) {
            refuse(
                Reason.TOO_MANY_DEFAULTS,
                "more than $MAX_OPTIONAL_PARAMETERS parameters have default values; every subset of defaults needs its own typed call",
            )
        }
        if (!supported) return null
        val model = CallableModel(name, parameters.filterNotNull())
        hijacker(model, rivals.shadowing, firstMask = 0)?.let {
            diagnostics.error(
                Reason.SHADOWED_CALL, function, subject,
                "Kotlin resolves the generated call to the $it instead, which it looks up before this function; rename one of them",
            )
            return null
        }
        val own = resolver.mapToJvmSignature(function)
        val overloads = rivals.overloads.filter { it.isConstructor() != function.isConstructor() || resolver.mapToJvmSignature(it) != own }
        hijacker(model, overloads, firstMask = 1)?.let {
            diagnostics.error(
                Reason.AMBIGUOUS_DEFAULT, function, subject,
                "a call that omits default arguments could resolve to the $it instead; no source form pins this overload",
            )
            return null
        }
        return model
    }

    /**
     * The generated calls pass a subset of the arguments by name and leave the rest to Kotlin's
     * overload resolution. Candidates are compared by parameter names only, so this errs towards
     * refusing.
     *
     * @param firstMask 1 for candidates that win only where the call omits a default (Kotlin
     *     prefers the one that needs fewer), 0 for candidates that win whenever they fit
     * @return a rendering of the first candidate that fits one of the generated calls, if any
     */
    private fun hijacker(model: CallableModel, candidates: Sequence<KSFunctionDeclaration>, firstMask: Int): String? {
        val optional = model.parameters.filter { it.optional }.map { it.name }
        val rivals = candidates.toList()
        for (mask in firstMask until (1 shl optional.size)) {
            val omitted = optional.filterIndexed { bit, _ -> mask and (1 shl bit) != 0 }.toSet()
            val passed = model.parameters.map { it.name }.filter { it !in omitted }.toSet()
            for (rival in rivals) {
                val names = rival.parameters.map { it.name?.asString() }
                val required = rival.parameters.filter { !it.hasDefault && !it.isVararg }.map { it.name?.asString() }
                if (names.containsAll(passed) && passed.containsAll(required)) {
                    val parameters = rival.parameters.joinToString(", ", "(", ")") { "${it.name?.asString()}: ${it.type}" }
                    return if (rival.isConstructor()) "constructor ${rival.parentDeclaration?.simpleName?.asString()}$parameters"
                    else "function ${rival.simpleName.asString()}$parameters"
                }
            }
        }
        return null
    }

    private fun property(property: KSPropertyDeclaration, subject: String): PropertyModel? {
        var supported = true
        fun refuse(reason: String, problem: String) {
            diagnostics.error(reason, property, subject, problem)
            supported = false
        }
        if (property.typeParameters.isNotEmpty()) refuse(Reason.TYPE_PARAMETERS, "a generic property has no single exact typed access")
        if (property.extensionReceiver != null) refuse(Reason.EXTENSION_RECEIVER, "an extension receiver is not an ordinary argument")
        if (property.hasContextParameters()) refuse(Reason.CONTEXT_PARAMETERS, "context parameters are resolved implicitly at the call site")
        if (Modifier.EXPECT in property.modifiers || Modifier.ACTUAL in property.modifiers) {
            refuse(Reason.EXPECT_ACTUAL, "an expect/actual property is not visible exactly")
        }
        val accessors = listOfNotNull(property, property.getter, property.setter)
        if (accessors.any { accessor -> accessor.annotations.any { it.isNamed(COMPOSABLE) } }) {
            refuse(Reason.COMPOSABLE, "the Compose compiler changes the signature of a @Composable accessor")
        }
        property.notCallableReason()?.let { refuse(Reason.NOT_CALLABLE, it) }
        val descriptor = resolver.mapToJvmSignature(property)
        if (descriptor == null) {
            if (supported) refuse(Reason.JVM_SIGNATURE, "KSP reports no JVM type for the property")
            return null
        }
        // KSP reports the declared type. The getter of a primitive property returns the wrapper
        // as soon as it overrides a getter of another JVM type, such as a generic one: the bridge
        // the compiler adds for that one delegates to it.
        val getterDescriptor =
            if (overridden(property).any { resolver.mapToJvmSignature(it) != descriptor }) types.boxed(descriptor) else descriptor
        val type = types.map(property.type.resolve(), getterDescriptor, property, subject) ?: return null
        val setter = property.setter
        val writable = property.isMutable && setter != null &&
            setter.modifiers.none { it == Modifier.PRIVATE || it == Modifier.PROTECTED || it == Modifier.INTERNAL }
        return if (supported) PropertyModel(property.simpleName.asString(), type, writable) else null
    }

    /** Every property of a supertype that [property] overrides, directly or not. */
    private fun overridden(property: KSPropertyDeclaration): Sequence<KSPropertyDeclaration> {
        val owner = property.parentDeclaration as? KSClassDeclaration
        if (owner == null || Modifier.OVERRIDE !in property.modifiers) return emptySequence()
        val name = property.simpleName.asString()
        return owner.getAllSuperTypes().mapNotNull { it.declaration as? KSClassDeclaration }
            .flatMap { it.getDeclaredProperties() }
            .filter { it.simpleName.asString() == name && resolver.overrides(property, it) }
    }

    // ---- @AccessFactory ---------------------------------------------------------------------

    private fun factory(symbol: KSAnnotated): FactoryModel? {
        val annotation = symbol.annotation(ACCESS_FACTORY)
        val file = symbol.containingFile
        if (symbol !is KSFunctionDeclaration || symbol.isConstructor() || symbol.origin != Origin.KOTLIN || file == null) {
            diagnostics.error(Reason.UNSUPPORTED_TARGET, symbol, describe(symbol), "@AccessFactory applies to Kotlin source functions of this compilation")
            return null
        }
        val qualified = symbol.qualifiedName?.asString()
        val subject = qualified ?: symbol.simpleName.asString()
        var supported = true
        fun refuse(reason: String, problem: String) {
            diagnostics.error(reason, symbol, subject, problem)
            supported = false
        }
        when (val owner = symbol.parentDeclaration) {
            null -> if (symbol.packageName.asString().isEmpty()) {
                refuse(Reason.DEFAULT_PACKAGE, "the function is in the root package, which generated code in a named package cannot reference")
            }
            is KSClassDeclaration -> when {
                owner.isLocal() -> refuse(Reason.LOCAL_DECLARATION, "a function of a local class cannot be called from generated code")
                owner.classKind != ClassKind.OBJECT -> refuse(
                    Reason.FACTORY_OWNER,
                    "a factory must be a top-level, object or companion-object function; this one needs an instance of ${owner.simpleName.asString()}",
                )
            }
            else -> refuse(Reason.LOCAL_DECLARATION, "a local function cannot be called from generated code")
        }
        if (qualified == null && supported) refuse(Reason.LOCAL_DECLARATION, "the function has no qualified name")
        if (!symbol.isEffectivelyPublic()) refuse(Reason.NOT_PUBLIC, "the function or an enclosing declaration is not public; an adapter would widen its visibility")
        val owner = symbol.parentDeclaration as? KSClassDeclaration
        val name = symbol.simpleName.asString()
        val rivals = when {
            // Qualified by an object, a class nested in it is found before the object's functions.
            owner != null -> Rivals(
                owner.getAllFunctions().filter { it.simpleName.asString() == name },
                owner.declarations.filterIsInstance<KSClassDeclaration>().filter { it.simpleName.asString() == name }.flatMap { it.getConstructors() },
            )
            // In a package, a class and a function of one name compete on equal terms.
            qualified != null -> Rivals(
                resolver.getFunctionDeclarationsByName(qualified, includeTopLevel = true) +
                    resolver.getClassDeclarationByName(resolver.getKSNameFromString(qualified))?.getConstructors().orEmpty(),
            )
            else -> Rivals(emptySequence())
        }
        val callable = callable(symbol, name, subject, rivals)
        if (!supported || callable == null) return null
        val key = (annotation.argument("key") as? String).orEmpty().ifEmpty { qualified!! }
        return FactoryModel(key, kotlinQualifiedName(qualified!!), callable, file)
    }

    private fun reportDuplicates(typeModels: List<TypeModel>, factories: List<FactoryModel>) {
        for ((key, group) in typeModels.groupBy { it.key }) {
            if (group.size > 1) {
                diagnostics.error(
                    Reason.DUPLICATE_KEY, null, "key ${kotlinString(key)}",
                    "claimed by ${group.map { it.binaryName }.sorted().joinToString(" and ")}",
                )
            }
        }
        for ((id, group) in factories.groupBy { it.key to it.callable.signature }) {
            if (group.size > 1) {
                diagnostics.error(
                    Reason.DUPLICATE_KEY, null, "factory key ${kotlinString(id.first)} with parameters (${id.second})",
                    "claimed by ${group.map { it.callee }.sorted().joinToString(" and ")}",
                )
            }
        }
    }

    // ---- @KeepReflection --------------------------------------------------------------------

    private fun keepRules(symbol: KSAnnotated): List<KeepRule> =
        symbol.annotations.filter { it.isNamed(KEEP_REFLECTION) }.mapNotNull { keepRule(symbol, it) }.toList()

    private fun keepRule(symbol: KSAnnotated, annotation: KSAnnotation): KeepRule? {
        val at = position(symbol)
        val subject = describe(at)
        val file = at.containingFile
        fun refuse(reason: String, problem: String): KeepRule? {
            diagnostics.error(reason, at, subject, problem)
            return null
        }
        if (file == null || symbol.origin != Origin.KOTLIN && symbol !is KSPropertyAccessor) {
            return refuse(Reason.UNSUPPORTED_TARGET, "@KeepReflection applies to Kotlin source declarations of this compilation")
        }
        val rationale = (annotation.argument("rationale") as? String).orEmpty()
        if (rationale.isBlank()) return refuse(Reason.KEEP_RATIONALE, "@KeepReflection needs a non-blank rationale; it is the provenance of the metadata entry")
        return when (symbol) {
            is KSClassDeclaration -> when {
                symbol.isLocal() -> refuse(Reason.LOCAL_DECLARATION, "a local class has no stable binary name")
                symbol.classKind == ClassKind.ENUM_ENTRY -> refuse(
                    Reason.KEEP_TARGET,
                    "an enum entry is a field of its enum class and has a class of its own only with a body; keep the enum class",
                )
                else -> KeepRule(symbol.binaryName(), KeepAccess.TYPE, null, null, rationale, file)
            }
            is KSFunctionDeclaration -> keepFunction(symbol, subject, rationale, file)
            is KSPropertyAccessor -> keepAccessor(symbol, subject, rationale, file)
            is KSPropertyDeclaration -> when (annotation.useSiteTarget) {
                AnnotationUseSiteTarget.FIELD -> keepField(symbol, subject, rationale, file)
                else -> refuse(
                    Reason.KEEP_TARGET,
                    "a property is up to three JVM members; name one with @get:KeepReflection, @set:KeepReflection or @field:KeepReflection",
                )
            }
            else -> refuse(Reason.KEEP_TARGET, "@KeepReflection applies to a class, constructor, function, property accessor or backing field")
        }
    }

    private fun keepFunction(function: KSFunctionDeclaration, subject: String, rationale: String, file: KSFile): KeepRule? {
        fun refuse(reason: String, problem: String): KeepRule? {
            diagnostics.error(reason, function, subject, problem)
            return null
        }
        if (function.parentDeclaration.let { it != null && it !is KSClassDeclaration } || function.isLocalMember()) {
            return refuse(Reason.LOCAL_DECLARATION, "a local function has no stable JVM name")
        }
        if (Modifier.SUSPEND in function.modifiers) return refuse(Reason.SUSPEND, "KSP does not report the continuation parameter of the JVM method")
        if (function.parameters.any { it.isVararg }) return refuse(Reason.VARARG, "KSP does not report the array type of the JVM parameter")
        if (function.extensionReceiver != null) return refuse(Reason.EXTENSION_RECEIVER, "the receiver is a hidden JVM parameter")
        if (function.hasContextParameters()) return refuse(Reason.CONTEXT_PARAMETERS, "context parameters are hidden JVM parameters")
        if (function.annotations.any { it.isNamed(COMPOSABLE) }) return refuse(Reason.COMPOSABLE, "the Compose compiler changes the signature of a @Composable function")
        if (function.typeParameters.any { it.isReified }) return refuse(Reason.TYPE_PARAMETERS, "a reified function has no JVM method that reflection can call")
        if (!function.isConstructor() && function.getVisibility() == Visibility.INTERNAL) {
            return refuse(Reason.MANGLED_JVM_NAME, "the JVM name of an internal function contains the module name")
        }
        val jvmAnnotations = function.annotations.mapNotNull { it.qualifiedName() }.toSet()
        if ("kotlin.jvm.JvmStatic" in jvmAnnotations || "kotlin.jvm.JvmOverloads" in jvmAnnotations) {
            return refuse(Reason.AMBIGUOUS_JVM_MEMBER, "@JvmStatic and @JvmOverloads compile to several JVM methods; an exact entry names one")
        }
        val signatureTypes = function.parameters.map { it.type.resolve() } + listOfNotNull(function.returnType?.resolve())
        if (signatureTypes.any { it.isValueClass() }) {
            return refuse(Reason.MANGLED_JVM_NAME, "a value class in the signature mangles the JVM name")
        }
        // KSP builds the descriptor from the Kotlin parameter list alone. Every shape whose JVM
        // method has another owner, name or parameter list must therefore be told apart here: an
        // entry for a member that does not exist is ignored by Native Image without a word.
        val declaring = function.parentDeclaration as? KSClassDeclaration
        if (declaring?.isValueClass() == true) return refuse(Reason.MANGLED_JVM_NAME, VALUE_CLASS_MEMBER)
        if (declaring == null && function.getVisibility() == Visibility.PRIVATE && file.isMultifilePart()) {
            return refuse(Reason.MANGLED_JVM_NAME, "a private function of a @JvmMultifileClass file lives under a mangled name in a compiler-named part class")
        }
        val hidden = when {
            !function.isConstructor() || declaring == null -> emptyList()
            declaring.classKind == ClassKind.ANNOTATION_CLASS ->
                return refuse(Reason.KEEP_TARGET, "an annotation class compiles to an interface without a constructor")
            declaring.classKind == ClassKind.ENUM_CLASS ->
                return refuse(Reason.JVM_SIGNATURE, "the JVM constructor of an enum also takes the entry name and ordinal, and reflection refuses to call it")
            // The one hidden parameter with a type the source states: the enclosing instance.
            Modifier.INNER in declaring.modifiers -> listOf((declaring.parentDeclaration as KSClassDeclaration).binaryName())
            else -> emptyList()
        }
        val owner = resolver.getOwnerJvmClassName(function)
        val name = if (function.isConstructor()) "<init>" else resolver.getJvmName(function)
        val parameterTypes = resolver.mapToJvmSignature(function)?.let(JvmDescriptors::parameters)
            ?.map { JvmDescriptors.typeName(it) }
        if (owner == null || name == null || parameterTypes == null || parameterTypes.size != function.parameters.size || parameterTypes.any { it == null }) {
            return refuse(Reason.JVM_SIGNATURE, "KSP reports no exact JVM owner, name and signature")
        }
        return KeepRule(owner, KeepAccess.INVOKE, name, hidden + parameterTypes.filterNotNull(), rationale, file)
    }

    private fun KSFile.isMultifilePart(): Boolean = annotations.any { it.isNamed("kotlin.jvm.JvmMultifileClass") }

    private fun keepAccessor(accessor: KSPropertyAccessor, subject: String, rationale: String, file: KSFile): KeepRule? {
        val property = accessor.receiver
        fun refuse(reason: String, problem: String): KeepRule? {
            diagnostics.error(reason, property, subject, problem)
            return null
        }
        if (property.isLocalMember()) return refuse(Reason.LOCAL_DECLARATION, "a local property has no JVM accessor")
        if (property.extensionReceiver != null) return refuse(Reason.EXTENSION_RECEIVER, "the receiver is a hidden JVM parameter")
        if (property.hasContextParameters()) return refuse(Reason.CONTEXT_PARAMETERS, "context parameters are hidden JVM parameters")
        if (property.parentDeclaration?.isValueClass() == true) return refuse(Reason.MANGLED_JVM_NAME, VALUE_CLASS_MEMBER)
        // The accessor's own modifier narrows the property's: `var x = 0; private set` has no setter method.
        val declared = property.getVisibility()
        if (declared == Visibility.PRIVATE || Modifier.PRIVATE in accessor.modifiers) {
            return refuse(Reason.KEEP_TARGET, "a private accessor may compile to bare field access without a method; use @field:KeepReflection")
        }
        if (declared == Visibility.INTERNAL || Modifier.INTERNAL in accessor.modifiers) {
            return refuse(Reason.MANGLED_JVM_NAME, "the JVM name of an internal accessor contains the module name")
        }
        val jvmAnnotations = (property.annotations + accessor.annotations).mapNotNull { it.qualifiedName() }.toSet()
        if ("kotlin.jvm.JvmStatic" in jvmAnnotations) {
            return refuse(Reason.AMBIGUOUS_JVM_MEMBER, "@JvmStatic compiles to several JVM methods; an exact entry names one")
        }
        if (Modifier.CONST in property.modifiers || "kotlin.jvm.JvmField" in jvmAnnotations) {
            return refuse(Reason.KEEP_TARGET, "a const val or @JvmField property is a bare field without accessor methods; use @field:KeepReflection")
        }
        if (accessor.annotations.any { it.isNamed(COMPOSABLE) }) return refuse(Reason.COMPOSABLE, "the Compose compiler changes the signature of a @Composable accessor")
        if (property.type.resolve().isValueClass()) return refuse(Reason.MANGLED_JVM_NAME, "a value class property type mangles the JVM accessor name")
        val owner = resolver.getOwnerJvmClassName(property)
        val name = resolver.getJvmName(accessor)
        val type = resolver.mapToJvmSignature(property)?.let(JvmDescriptors::typeName)
        if (owner == null || name == null || type == null) return refuse(Reason.JVM_SIGNATURE, "KSP reports no exact JVM owner, name and type")
        val parameterTypes = if (accessor is KSPropertyGetter) emptyList() else listOf(type)
        return KeepRule(owner, KeepAccess.INVOKE, name, parameterTypes, rationale, file)
    }

    private fun keepField(property: KSPropertyDeclaration, subject: String, rationale: String, file: KSFile): KeepRule? {
        fun refuse(reason: String, problem: String): KeepRule? {
            diagnostics.error(reason, property, subject, problem)
            return null
        }
        if (property.isLocalMember()) return refuse(Reason.LOCAL_DECLARATION, "a local property has no JVM field")
        if (!property.hasBackingField) return refuse(Reason.KEEP_TARGET, "the property has no backing field")
        val declaring = property.parentDeclaration as? KSClassDeclaration
        if (declaring?.isCompanionObject == true) {
            return refuse(
                Reason.KEEP_TARGET,
                "the backing field of a companion-object property is declared in the enclosing class or in the companion, depending on both; keep the accessor or the type",
            )
        }
        if (declaring?.isValueClass() == true) return refuse(Reason.MANGLED_JVM_NAME, VALUE_CLASS_MEMBER)
        if (declaring == null && Modifier.CONST !in property.modifiers && file.isMultifilePart()) {
            return refuse(Reason.MANGLED_JVM_NAME, "the backing field of a property in a @JvmMultifileClass file lives in a compiler-named part class")
        }
        val owner = resolver.getOwnerJvmClassName(property)
            ?: return refuse(Reason.JVM_SIGNATURE, "KSP reports no JVM owner for the field")
        return KeepRule(owner, KeepAccess.FIELD, property.simpleName.asString(), null, rationale, file)
    }

    // ---- shared helpers ---------------------------------------------------------------------

    /** Where to report: an accessor has no source position of its own. */
    private fun position(symbol: KSAnnotated): KSNode = if (symbol is KSPropertyAccessor) symbol.receiver else symbol

    private fun KSAnnotated.annotation(name: String): KSAnnotation = annotations.first { it.isNamed(name) }

    private fun KSAnnotation.qualifiedName(): String? = annotationType.resolve().declaration.qualifiedName?.asString()

    private fun KSAnnotation.isNamed(name: String): Boolean =
        shortName.asString() == name.substringAfterLast('.') && qualifiedName() == name

    private fun KSAnnotation.argument(name: String): Any? = arguments.firstOrNull { it.name?.asString() == name }?.value

    private fun KSClassDeclaration.isLocal(): Boolean =
        qualifiedName == null || generateSequence<KSDeclaration>(this) { it.parentDeclaration }.any { it !is KSClassDeclaration }

    private fun KSDeclaration.isLocalMember(): Boolean =
        generateSequence(parentDeclaration) { it.parentDeclaration }.any { it !is KSClassDeclaration }

    private fun KSFunctionDeclaration.hasContextParameters(): Boolean =
        contextParameters.isNotEmpty() || text.hasContextModifier(this)

    private fun KSPropertyDeclaration.hasContextParameters(): Boolean =
        contextParameters.isNotEmpty() || text.hasContextModifier(this)

    private fun KSDeclaration.isEffectivelyPublic(): Boolean =
        generateSequence(this) { it.parentDeclaration }.all { it.getVisibility() == Visibility.PUBLIC }

    private fun KSType.isValueClass(): Boolean = valueClass() != null

    /** The value class this type is, through any type alias, or null. */
    private fun KSType.valueClass(): KSDeclaration? {
        var current = this
        while (true) {
            val alias = current.declaration as? KSTypeAlias ?: break
            current = alias.type.resolve()
        }
        return current.declaration.takeIf { it.isValueClass() }
    }

    private fun KSDeclaration.isValueClass(): Boolean = Modifier.VALUE in modifiers || Modifier.INLINE in modifiers

    /** Why generated code could not call the declaration, although it is public. */
    private fun KSAnnotated.notCallableReason(): String? {
        for (annotation in annotations) {
            val declaration = annotation.annotationType.resolve().declaration
            if (declaration.qualifiedName?.asString() == "kotlin.Deprecated") {
                val level = annotation.argument("level").toString()
                if (level.endsWith("ERROR") || level.endsWith("HIDDEN")) return "it is deprecated with level ${level.substringAfterLast('.')} and cannot be called"
            }
            if (declaration.annotations.any { it.shortName.asString() == "RequiresOptIn" && it.qualifiedName() == "kotlin.RequiresOptIn" }) {
                return "calling it requires opting in to @${annotation.shortName.asString()}, which generated code must not do on the caller's behalf"
            }
        }
        return null
    }

    private fun describe(node: KSNode): String = when (node) {
        is KSFunctionDeclaration if node.isConstructor() && node.parentDeclaration != null -> describe(node.parentDeclaration!!) + " constructor"
        is KSDeclaration -> node.qualifiedName?.asString() ?: node.simpleName.asString()
        is KSPropertyAccessor -> describe(node.receiver) + if (node is KSPropertyGetter) " getter" else " setter"
        is KSValueParameter -> "parameter ${node.name?.asString() ?: node}"
        else -> node.toString()
    }
}
