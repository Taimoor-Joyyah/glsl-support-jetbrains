#include <jni.h>

// Simulate the 1.3 compiler without loading a previous distribution.
extern "C" JNIEXPORT jint JNICALL Java_com_glslsupport_bridge_NativeCompiler_abi(JNIEnv *, jclass) {
    return 2;
}
