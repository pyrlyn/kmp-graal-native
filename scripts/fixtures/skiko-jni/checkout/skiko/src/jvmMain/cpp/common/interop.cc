// Fixture for scripts/test-skiko-jni-inventory.py: the lookup shapes of Skiko's interop.cc.
#include <jni.h>

#define SKIA_CLASS(name) "org/jetbrains/skia/" name
#define LOOKUP_METHOD(env, cls, name, signature) (env)->GetMethodID((cls), (name), (signature))

namespace java {
    namespace lang {
        namespace RuntimeException {
            jclass cls;

            void onLoad(JNIEnv* env) {
                jclass local = env->FindClass("java/lang/RuntimeException");
                cls = static_cast<jclass>(env->NewGlobalRef(local));
            }
        }
    }
}

namespace skija {
    namespace Shape {
        jclass cls;
        jmethodID makeInts;
        jmethodID makeFloats;
        jmethodID area;
        jmethodID ctor;
        jfieldID left;
        jfieldID count;

        void onLoad(JNIEnv* env) {
            jclass local = env->FindClass("org/jetbrains/skia/Shape");
            cls = static_cast<jclass>(env->NewGlobalRef(local));
            makeInts = env->GetStaticMethodID(cls, "make", "(II)Lorg/jetbrains/skia/Shape;");
            makeFloats = env->GetStaticMethodID(cls, "make", "(FF)Lorg/jetbrains/skia/Shape;");
            area = env->GetMethodID(cls, "area", "()F");
            ctor = env->GetMethodID(cls, "<init>", "(I)V");
            left = env->GetFieldID(cls, "left", "I");
            count = env->GetStaticFieldID(cls, "count", "J");
        }
    }

    namespace Label {
        jclass cls;
        jmethodID getText;

        void onLoad(JNIEnv* env) {
            jclass local = env->FindClass(SKIA_CLASS("Label"));
            cls = static_cast<jclass>(env->NewGlobalRef(local));
            getText = LOOKUP_METHOD(env, cls, "getText", "()Ljava/lang/String;");
        }
    }

    void onLoad(JNIEnv* env) {
        Shape::onLoad(env);
        Label::onLoad(env);
    }
}

static jmethodID findMethod(JNIEnv* env, const char* className, const char* name, const char* signature) {
    jclass cls = env->FindClass(className);
    return env->GetMethodID(cls, name, signature);
}

extern "C" JNIEXPORT void JNICALL Java_org_jetbrains_skia_ShapeKt__1nNotify(JNIEnv* env, jclass, jobject listener) {
    jmethodID run = findMethod(env, "java/lang/Runnable", "run", "()V");
    env->CallVoidMethod(listener, run);
}

extern "C" JNIEXPORT jobjectArray JNICALL Java_org_jetbrains_skia_ShapeKt__1nSplit(JNIEnv* env, jclass, jint count) {
    if (count < 0) {
        env->ThrowNew(java::lang::RuntimeException::cls, "negative count");
        return nullptr;
    }
    return env->NewObjectArray(count, skija::Shape::cls, nullptr);
}

extern "C" JNIEXPORT jclass JNICALL Java_org_jetbrains_skia_ShapeKt__1nResolve(JNIEnv* env, jclass, jstring name) {
    const char* chars = env->GetStringUTFChars(name, nullptr);
    jclass resolved = env->FindClass(chars);
    env->ReleaseStringUTFChars(name, chars);
    return resolved;
}

#if 0
void retired(JNIEnv* env) {
    jclass cls = env->FindClass("org/jetbrains/skia/Retired");
    env->GetMethodID(cls, "gone", "()V");
}
#endif
