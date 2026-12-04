package example;

import dev.pyrlyn.kmpgraal.runtime.RuntimeEnvironment;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.type.CIntPointer;

/** Example versioned C boundary. No Java object or exception crosses it. */
public final class Bridge {
    public static final int ABI_VERSION = 1;
    public static final int OK = 0, NULL_OUTPUT = 1, OVERFLOW = 2, INTERNAL_ERROR = 3;

    private Bridge() {}

    @CEntryPoint(name = "kmp_abi_version")
    public static int abiVersion(IsolateThread thread) {
        return ABI_VERSION;
    }

    @CEntryPoint(name = "kmp_is_native_shared_library")
    public static int isSharedLibrary(IsolateThread thread) {
        return RuntimeEnvironment.isNativeSharedLibrary() && !RuntimeEnvironment.isNativeExecutable() ? 1 : 0;
    }

    @CEntryPoint(name = "kmp_checked_add_i32")
    public static int checkedAdd(IsolateThread thread, int a, int b, CIntPointer output) {
        if (output.isNull()) return NULL_OUTPUT;
        final int result;
        try {
            result = InteropMathKt.checkedAdd(a, b);
        } catch (ArithmeticException overflow) {
            return OVERFLOW;
        } catch (RuntimeException failure) {
            return INTERNAL_ERROR;
        }
        // The C caller owns and validates this writable pointer. No writes on status failure.
        output.write(result);
        return OK;
    }
}
