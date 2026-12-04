package dev.pyrlyn.kmpgraal.runtime;

/**
 * Optional, dependency-free context detection for JVM applications run by Graal Native Image.
 * These are the documented stable ImageInfo property values, deliberately not a security boundary.
 */
public final class RuntimeEnvironment {
    private static final String IMAGE_CODE = "org.graalvm.nativeimage.imagecode";
    private static final String IMAGE_KIND = "org.graalvm.nativeimage.kind";

    private RuntimeEnvironment() {}

    public static boolean isNativeImageRuntime() {
        return "runtime".equals(System.getProperty(IMAGE_CODE));
    }

    public static boolean isNativeImageBuildTime() {
        return "buildtime".equals(System.getProperty(IMAGE_CODE));
    }

    public static boolean isNativeExecutable() {
        return isNativeImageRuntime() && "executable".equals(System.getProperty(IMAGE_KIND));
    }

    public static boolean isNativeSharedLibrary() {
        return isNativeImageRuntime() && "shared".equals(System.getProperty(IMAGE_KIND));
    }
}
