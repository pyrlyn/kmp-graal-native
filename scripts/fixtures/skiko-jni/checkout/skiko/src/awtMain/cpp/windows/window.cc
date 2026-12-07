// Fixture: a lookup that exists only in the Windows source tree.
#include <jni.h>

extern "C" JNIEXPORT void JNICALL Java_org_jetbrains_skiko_WindowKt_report(JNIEnv* env, jclass, jstring message) {
    static jclass cls = (jclass) env->NewGlobalRef(env->FindClass("org/jetbrains/skiko/WindowErrors"));
    static jmethodID method = env->GetStaticMethodID(cls, "report", "(Ljava/lang/String;)V");
    env->CallStaticVoidMethod(cls, method, message);
}
