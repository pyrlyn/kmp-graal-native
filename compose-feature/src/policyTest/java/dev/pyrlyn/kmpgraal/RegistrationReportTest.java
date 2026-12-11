package dev.pyrlyn.kmpgraal;

import java.io.IOException;
import java.nio.file.Files;

/** main()-style checks for the hosted registration report, no test framework dependency. */
public final class RegistrationReportTest {
    private static int checks;

    private static void eq(Object expected, Object actual) {
        checks++;
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) throws IOException {
        var policy = RegistrationPolicy.defaults().withApplicationPackage("com.example.app").withApplicationJarStem("shared");
        var report = new RegistrationReport("example.AppFeature", true, policy);
        report.add(new RegistrationReport.ClassEntry("skiko-awt-0.150.2.jar", "org.jetbrains.skia.Canvas",
            RegistrationReport.Reflection.QUERY, true, 1, 2, 3));
        report.add(new RegistrationReport.ClassEntry("shared-1.0.jar", "com.example.app.Main$Nested",
            RegistrationReport.Reflection.INVOKE, false, 1, -1, 0));
        report.add(new RegistrationReport.ResourceEntry("skiko-awt-runtime-macos-arm64-0.150.2.jar", "libskiko-macos-arm64.dylib"));
        report.add(new RegistrationReport.UnresolvedEntry("x.jar", "org.jetbrains.skiko.Optional",
            "java.lang.NoClassDefFoundError: a/\"quoted\"\\path\n"));

        eq(1L, report.jniClasses());
        eq(2L, report.reflectionClasses());
        eq(1, report.resourceCount());
        eq(1, report.unresolvedCount());
        eq("""
            {
              "schema": 1,
              "feature": "example.AppFeature",
              "composePresent": true,
              "policy": {"applicationPackages": ["com.example.app"], "applicationJarStems": ["shared"]},
              "summary": {"jni": 1, "reflection": 2, "resources": 1, "unresolved": 1},
              "classes": [
                {"jar": "skiko-awt-0.150.2.jar", "type": "org.jetbrains.skia.Canvas", "reflection": "query", "jni": true, "constructors": 1, "methods": 2, "fields": 3},
                {"jar": "shared-1.0.jar", "type": "com.example.app.Main$Nested", "reflection": "invoke", "jni": false, "constructors": 1, "methods": -1, "fields": 0}
              ],
              "resources": [
                {"jar": "skiko-awt-runtime-macos-arm64-0.150.2.jar", "name": "libskiko-macos-arm64.dylib"}
              ],
              "unresolved": [
                {"jar": "x.jar", "type": "org.jetbrains.skiko.Optional", "reason": "java.lang.NoClassDefFoundError: a/\\"quoted\\"\\\\path\\n"}
              ]
            }
            """, report.toJson());

        var empty = new RegistrationReport("dev.pyrlyn.kmpgraal.ComposeNativeImageFeature", false, RegistrationPolicy.defaults());
        eq("""
            {
              "schema": 1,
              "feature": "dev.pyrlyn.kmpgraal.ComposeNativeImageFeature",
              "composePresent": false,
              "policy": {"applicationPackages": [], "applicationJarStems": []},
              "summary": {"jni": 0, "reflection": 0, "resources": 0, "unresolved": 0},
              "classes": [],
              "resources": [],
              "unresolved": []
            }
            """, empty.toJson());
        eq("\"\\u0001\\t\"", RegistrationReport.quote("\u0001\t"));

        empty.add(new RegistrationReport.ContractEntry("native", true, java.util.List.of(), java.util.List.of(), 0, 0, java.util.List.of(),
            java.util.List.of(new RegistrationReport.ResourceEntry("native-1.0.jar", "lib-x64.dylib")), java.util.List.of()));
        eq(true, empty.toJson().contains("""
            "contracts": [
                {"id": "native", "applied": true, "jniScopes": [], "reflectionScopes": [], "replacedJniClasses": 0, \
            "replacedReflectionClasses": 0, "problems": [], \
            "excludedResources": [{"jar": "native-1.0.jar", "name": "lib-x64.dylib"}], "exact": []}
              ]
            """.stripTrailing()));

        // The report directory may not exist yet: the build creates it on demand.
        var dir = Files.createTempDirectory("registration-report-test");
        var file = dir.resolve("nested/report.json");
        try {
            report.write(file);
            eq(report.toJson(), Files.readString(file));
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(file.getParent());
            Files.deleteIfExists(dir);
        }
        System.out.println("RegistrationReport: " + checks + " checks passed");
    }
}
