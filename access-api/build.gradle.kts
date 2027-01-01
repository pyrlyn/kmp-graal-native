import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    alias(libs.plugins.kotlinJvm)
    `java-library`
    `maven-publish`
}
group = "io.github.pyrlyn"
version = libs.versions.kmpGraalNative.get()
kotlin {
    jvmToolchain(21)
    // `check` compares the public API with api/*.api; after an intended change run updateKotlinAbi.
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation()
    compilerOptions {
        // Java callers can pass null, and the contract answers with the NullPointerException
        // messages of Objects.requireNonNull, not with the compiler-generated parameter check.
        freeCompilerArgs.add("-Xno-param-assertions")
        // New interfaces: real JVM default methods, no DefaultImpls class and no synthetic
        // static bridges added to the public API.
        jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)
        // The artifact promises not to link java.lang.invoke; indy string concatenation does.
        freeCompilerArgs.add("-Xstring-concat=inline")
    }
}
java {
    withSourcesJar()
    withJavadocJar()
}
val apiTestSources = sourceSets.create("apiTest") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations[apiTestSources.implementationConfigurationName].extendsFrom(configurations.implementation.get())
// The test reads the internal default-mask limit.
kotlin.target.compilations.named("apiTest") {
    associateWith(kotlin.target.compilations.getByName("main"))
}
val apiTest = tasks.register<JavaExec>("apiTest") {
    dependsOn(apiTestSources.classesTaskName)
    classpath = apiTestSources.runtimeClasspath
    mainClass.set("dev.pyrlyn.kmpgraal.access.AccessApiTest")
    // The test also proves the artifact itself links no reflection API.
    args(tasks.compileKotlin.get().destinationDirectory.get().asFile.absolutePath)
}
tasks.check { dependsOn(apiTest) }
apply(from = rootDir.resolve("../gradle/pom-license.gradle.kts"))

publishing {
    publications {
        create<MavenPublication>("accessApi") { from(components["java"]) }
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
            description.set("Annotations and registry contracts for generated reflection-free access adapters")
            url.set("https://github.com/pyrlyn/kmp-graal-native")
            scm {
                url.set("https://github.com/pyrlyn/kmp-graal-native")
                connection.set("scm:git:https://github.com/pyrlyn/kmp-graal-native.git")
            }
        }
    }
}
