package dev.pyrlyn.kmpgraal.access.codegen.fixture;

import dev.pyrlyn.kmpgraal.access.ParameterAccess;
import dev.pyrlyn.kmpgraal.access.TypeAccess;
import fixture.generated.FixtureAccess;

/** Plain Java use of a generated registry: no Kotlin source, no KSP on this side. */
final class JavaCaller {
    private JavaCaller() {}

    static String describeDefaults() {
        TypeAccess<?> type = FixtureAccess.INSTANCE.require("fixture.Defaults");
        Object instance = type.constructor(String.class, int.class, String.class, String.class)
            .newInstance("java", ParameterAccess.DEFAULT, ParameterAccess.DEFAULT, null);
        return (String) type.function("describe", String.class, String.class)
            .invoke(instance, "[", ParameterAccess.DEFAULT);
    }

    static Object productPrice() {
        Object product = FixtureAccess.INSTANCE.factory("product", String.class, int.class).create("java", 12);
        return ((fixture.Product) product).getPrice();
    }
}
