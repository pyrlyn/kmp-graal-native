// Fixture: an excluded tree (Kotlin/Native and JS/Wasm); nothing here may reach the profile.
void ignored(JNIEnv* env) {
    env->FindClass("org/jetbrains/skia/NotJvm");
}
