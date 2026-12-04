plugins {
    `java-gradle-plugin`
    `maven-publish`
}
group = "dev.pyrlyn.kmpgraal"
version = "0.1.0-SNAPSHOT"
java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
    withSourcesJar()
}
dependencies {
    implementation("org.graalvm.buildtools:native-gradle-plugin:1.1.17")
}
gradlePlugin {
    plugins {
        create("kmpGraalNative") {
            id = "dev.pyrlyn.kmp-graal-native"
            implementationClass = "dev.pyrlyn.kmpgraal.gradle.KmpGraalNativePlugin"
            displayName = "KMP GraalVM Native Image integration"
            description = "Build existing Kotlin JVM output as a Native Image executable"
        }
    }
}
