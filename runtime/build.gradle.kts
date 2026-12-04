plugins { `java-library`; `maven-publish` }
group = "dev.pyrlyn.kmpgraal"
version = "0.1.0-SNAPSHOT"
java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
    withSourcesJar()
}
val runtimeTestSources = sourceSets.create("runtimeTest") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
val runtimeTest = tasks.register<JavaExec>("runtimeTest") {
    dependsOn(runtimeTestSources.classesTaskName)
    classpath = runtimeTestSources.runtimeClasspath
    mainClass.set("dev.pyrlyn.kmpgraal.runtime.RuntimeTest")
}
tasks.check { dependsOn(runtimeTest) }
publishing {
    publications {
        create<MavenPublication>("runtime") { from(components["java"]) }
    }
}
