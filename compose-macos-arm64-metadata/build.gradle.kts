plugins { `java-library`; `maven-publish` }
group = "dev.pyrlyn.kmpgraal"
version = "0.1.0-macos-arm64-graal25.4.4.1.1-compose1.12.2"
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }
publishing {
    publications {
        create<MavenPublication>("metadata") { from(components["java"]) }
    }
}
