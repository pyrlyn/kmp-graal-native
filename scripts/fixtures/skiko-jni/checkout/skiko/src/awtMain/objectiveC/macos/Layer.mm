// Fixture: the class comes from the receiver of a native method, never from a string.
#import <jni.h>

extern "C" JNIEXPORT void JNICALL Java_org_jetbrains_skiko_Layer_attach(JNIEnv* env, jobject layer) {
    jclass cls = env->GetObjectClass(layer);
    jmethodID method = env->GetMethodID(cls, "onAttached", "(Z)V");
    env->CallVoidMethod(layer, method, true);
}
