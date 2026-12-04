package example;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Path;

/** JDK 25 FFM fixture; intentionally separate from the Java 21 runtime artifact. */
public final class FfmSmoke {
    public static int doubleValue(int value) {
        // Only bounded fixture input crosses the synchronous callback boundary.
        return value * 2;
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }

    public static void main(String[] args) throws Throwable {
        if (args.length != 1) throw new IllegalArgumentException("Pass path to the fixture shared library");
        Linker linker = Linker.nativeLinker();
        ValueLayout.OfInt cInt = (ValueLayout.OfInt) linker.canonicalLayouts().get("int");
        var pointer = linker.canonicalLayouts().get("void*");
        MemorySegment output;
        try (Arena arena = Arena.ofConfined()) {
            var library = SymbolLookup.libraryLookup(Path.of(args[0]), arena);
            var add = linker.downcallHandle(library.find("ffi_checked_add").orElseThrow(),
                FunctionDescriptor.of(cInt, cInt, cInt, pointer));
            var apply = linker.downcallHandle(library.find("ffi_apply").orElseThrow(),
                FunctionDescriptor.of(cInt, cInt, pointer, pointer));
            var target = MethodHandles.lookup().findStatic(FfmSmoke.class, "doubleValue",
                MethodType.methodType(int.class, int.class));
            var stub = linker.upcallStub(target, FunctionDescriptor.of(cInt, cInt), arena);
            output = arena.allocate(cInt);
            check((int) add.invokeExact(20, 22, output) == 0 && output.get(cInt, 0) == 42, "downcall result");
            output.set(cInt, 0, 123);
            check((int) add.invokeExact(Integer.MAX_VALUE, 1, output) == 2 &&
                output.get(cInt, 0) == 123, "overflow leaves output unchanged");
            check((int) add.invokeExact(1, 2, MemorySegment.NULL) == 1, "null output error");
            check((int) apply.invokeExact(21, stub, output) == 0 && output.get(cInt, 0) == 42, "synchronous upcall");
            check((int) apply.invokeExact(21, MemorySegment.NULL, output) == 1, "null callback error");
        }
        check(!output.scope().isAlive(), "arena closed");
        try {
            output.get(cInt, 0);
            throw new AssertionError("closed arena remained accessible");
        } catch (IllegalStateException expected) {
            // No native call is made after the callback/library arena closes.
        }
        System.out.println("PASS: FFM downcall, direct upcall, status and confined arena lifecycle");
    }
}
