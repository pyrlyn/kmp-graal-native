import java.time.Duration
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    alias(libs.plugins.kotlinJvm)
    `maven-publish`
}
group = "io.github.pyrlyn"
version = libs.versions.kmpGraalNative.get()
kotlin {
    jvmToolchain(21)
    // `check` compares the public API with api/*.api; after an intended change run updateKotlinAbi.
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation()
}
java {
    withSourcesJar()
    withJavadocJar()
}
dependencies {
    implementation(libs.ksp.api)
}

val fixtures = layout.projectDirectory.dir("src/fixtures")

// Generator golden tests: main()-style, the processor runs in-process through KSP's own
// programmatic entry point instead of a nested Gradle build.
val codegenTestSources = sourceSets.create("codegenTest") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations[codegenTestSources.implementationConfigurationName].extendsFrom(configurations.implementation.get())
// The tests read the processor's internal reason list to prove every refusal has a fixture.
kotlin.target.compilations.named("codegenTest") {
    associateWith(kotlin.target.compilations.getByName("main"))
}
dependencies {
    add(codegenTestSources.implementationConfigurationName, libs.ksp.aa.embeddable)
    // KSPJvmConfig lives here; aa-embeddable declares it for runtime only.
    add(codegenTestSources.implementationConfigurationName, libs.ksp.common.deps)
}
// Libraries the fixture sources are resolved against; kept apart from the harness classpath on purpose.
val fixtureLibraries = configurations.dependencyScope("fixtureLibraries")
val fixtureLibraryClasspath = configurations.resolvable("fixtureLibraryClasspath") {
    extendsFrom(fixtureLibraries.get())
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_API))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
    }
}
dependencies {
    add(fixtureLibraries.name, libs.kmp.graal.native.access.api)
    add(fixtureLibraries.name, kotlin("stdlib"))
}
val codegenTest = tasks.register<JavaExec>("codegenTest") {
    dependsOn(codegenTestSources.classesTaskName)
    classpath = codegenTestSources.runtimeClasspath
    mainClass.set("dev.pyrlyn.kmpgraal.access.codegen.CodegenTestKt")
    // The embedded compiler frontend can keep a JVM alive; a stuck test must not hold a CI job
    // or a shared build lock.
    timeout.set(Duration.ofMinutes(10))
    val work = layout.buildDirectory.dir("codegenTest")
    inputs.dir(fixtures).withPropertyName("fixtures")
    inputs.files(fixtureLibraryClasspath).withPropertyName("fixtureLibraries")
    outputs.dir(work).withPropertyName("work")
    systemProperty("accessCodegen.fixtures", fixtures.asFile.absolutePath)
    systemProperty("accessCodegen.work", work.get().asFile.absolutePath)
    systemProperty("accessCodegen.libraries", fixtureLibraryClasspath.get().asPath)
    // -PupdateGolden=true rewrites the committed expectations; review the diff before committing.
    systemProperty("accessCodegen.update", providers.gradleProperty("updateGolden").getOrElse("false"))
}

// The committed golden sources are compiled with the real Kotlin compiler next to the fixture
// inputs and exercised, so a golden file that does not compile or misbehaves fails the build.
val fixtureRunSources = sourceSets.create("fixtureRun") {
    kotlin.srcDir(fixtures.dir("static/input"))
    kotlin.srcDir(fixtures.dir("static/expected/kotlin"))
    kotlin.srcDir(fixtures.dir("names/input"))
    kotlin.srcDir(fixtures.dir("names/expected/kotlin"))
    kotlin.srcDir(fixtures.dir("metadata/input"))
    resources.srcDir(fixtures.dir("metadata/expected/resources"))
}
dependencies {
    add(fixtureRunSources.implementationConfigurationName, libs.kmp.graal.native.access.api)
}
val fixtureRun = tasks.register<JavaExec>("fixtureRun") {
    dependsOn(fixtureRunSources.classesTaskName)
    // Golden files are compared first: a stale one should fail as a diff, not as a compile error here.
    mustRunAfter(codegenTest)
    classpath = fixtureRunSources.runtimeClasspath
    mainClass.set("dev.pyrlyn.kmpgraal.access.codegen.fixture.FixtureRunTestKt")
    args("all", fixtureRunSources.kotlin.classesDirectory.get().asFile.absolutePath)
}
// What scripts/access-native-smoke.sh builds on: the lines a strict Native Image of the same
// program has to print, and the class path to build that image from.
tasks.register<JavaExec>("fixtureNativeInputs") {
    dependsOn(fixtureRunSources.classesTaskName)
    classpath = fixtureRunSources.runtimeClasspath
    mainClass.set("dev.pyrlyn.kmpgraal.access.codegen.fixture.FixtureRunTestKt")
    args("portable", "fixture.keep.")
    val directory = layout.buildDirectory.dir("fixtureNative")
    val runtimeClasspath = fixtureRunSources.runtimeClasspath
    outputs.dir(directory).withPropertyName("directory")
    doFirst {
        val target = directory.get().asFile.apply { mkdirs() }
        target.resolve("classpath.txt").writeText(runtimeClasspath.asPath)
        standardOutput = target.resolve("jvm.txt").outputStream()
    }
}
tasks.named(fixtureRunSources.getCompileTaskName("kotlin")) { mustRunAfter(codegenTest) }
tasks.check { dependsOn(codegenTest, fixtureRun) }

apply(from = rootDir.resolve("../gradle/pom-license.gradle.kts"))

publishing {
    publications {
        create<MavenPublication>("accessCodegen") { from(components["java"]) }
    }
}

// Release audit writes only to an explicitly supplied local file repository.
// No remote publication destination or credentials are configured.
tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
publishing {
    providers.gradleProperty("stagingRepositoryDir").orNull?.let { directory ->
        repositories {
            maven {
                name = "staging"
                url = uri(file(directory))
            }
        }
    }
    publications.withType<MavenPublication>().configureEach {
        pom {
            name.convention(project.name)
            description.set("Optional KSP processor generating reflection-free access adapters and exact reachability metadata")
            url.set("https://github.com/pyrlyn/kmp-graal-native")
            scm {
                url.set("https://github.com/pyrlyn/kmp-graal-native")
                connection.set("scm:git:https://github.com/pyrlyn/kmp-graal-native.git")
            }
        }
    }
}
