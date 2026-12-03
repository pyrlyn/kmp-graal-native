plugins { id("dev.pyrlyn.kmp-graal-native") }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }
kmpGraalNative {
    mainClass.set("example.Plain")
    imageName.set("plain-example")
    composeFeature.set(false)
}
