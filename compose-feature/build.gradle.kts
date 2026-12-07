plugins {
    `java-library`
    `maven-publish`
}

group = "io.github.pyrlyn"
version = libs.versions.kmpGraalNative.get()

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
    withSourcesJar()
    withJavadocJar()
}

dependencies {
    // Hosted only: never put the Graal SDK into the consumer runtime distribution.
    compileOnly(libs.graal.sdk.nativeimage)
}

val policyTestSources = sourceSets.create("policyTest") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}

val policyTest = tasks.register<JavaExec>("policyTest") {
    dependsOn(policyTestSources.classesTaskName)
    classpath = policyTestSources.runtimeClasspath
    mainClass.set("dev.pyrlyn.kmpgraal.RegistrationPolicyTest")
}

val scannerTest = tasks.register<JavaExec>("scannerTest") {
    dependsOn(policyTestSources.classesTaskName)
    classpath = policyTestSources.runtimeClasspath
    mainClass.set("dev.pyrlyn.kmpgraal.ClasspathJarScannerTest")
}

val reportTest = tasks.register<JavaExec>("reportTest") {
    dependsOn(policyTestSources.classesTaskName)
    classpath = policyTestSources.runtimeClasspath
    mainClass.set("dev.pyrlyn.kmpgraal.RegistrationReportTest")
}

val directivesTest = tasks.register<JavaExec>("directivesTest") {
    dependsOn(policyTestSources.classesTaskName)
    classpath = policyTestSources.runtimeClasspath
    mainClass.set("dev.pyrlyn.kmpgraal.FeatureDirectivesTest")
}

tasks.check { dependsOn(policyTest, scannerTest, reportTest, directivesTest) }

apply(from = rootDir.resolve("../gradle/pom-license.gradle.kts"))

publishing {
    publications {
        create<MavenPublication>("library") {
            from(components["java"])
        }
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
            description.set("Hosted Compose Desktop and Skiko reachability Feature")
            url.set("https://github.com/pyrlyn/kmp-graal-native")
            scm {
                url.set("https://github.com/pyrlyn/kmp-graal-native")
                connection.set("scm:git:https://github.com/pyrlyn/kmp-graal-native.git")
            }
        }
    }
}
