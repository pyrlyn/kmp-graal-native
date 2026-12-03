plugins {
    `java-library`
    `maven-publish`
}

group = "dev.pyrlyn.kmpgraal"
version = "0.1.0-SNAPSHOT"

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
    withSourcesJar()
}

dependencies {
    // Hosted only: never put the Graal SDK into the consumer runtime distribution.
    compileOnly("org.graalvm.sdk:nativeimage:25.4.4.1.1")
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

tasks.check { dependsOn(policyTest) }

publishing {
    publications {
        create<MavenPublication>("library") {
            from(components["java"])
        }
    }
}
