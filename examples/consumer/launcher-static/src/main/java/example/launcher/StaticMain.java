package example.launcher;

import consumer.access.ConsumerAccess;
import dev.pyrlyn.kmpgraal.access.TypeAccess;
import example.MainKt;

/**
 * Entry point of the "with adapter" variant. It takes the same type key as the reflective
 * {@code example.MainKt} and resolves it through the generated registry instead of
 * {@code Class.forName}. Plain Java on purpose: the registry needs no Kotlin or KSP at the call site.
 */
public final class StaticMain {
    private StaticMain() {}

    public static void main(String[] args) {
        if (args.length != 1) throw new IllegalArgumentException("Expected exactly one type key");
        TypeAccess<?> type = ConsumerAccess.INSTANCE.require(args[0]);
        Object instance = type.constructor().newInstance();
        MainKt.report(type.function("suffix").invoke(instance));
    }
}
