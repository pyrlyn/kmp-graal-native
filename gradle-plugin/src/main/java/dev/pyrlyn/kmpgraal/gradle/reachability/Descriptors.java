package dev.pyrlyn.kmpgraal.gradle.reachability;

import java.util.ArrayList;
import java.util.List;

/**
 * JVM descriptors to the type spelling of reachability metadata ("int", "java.lang.String[]",
 * "a.Outer$Inner"). Contracts use descriptors because JNI lookups do; metadata uses type names.
 */
final class Descriptors {
    private Descriptors() {}

    static boolean isMethod(String descriptor) {
        return parameterTypes(descriptor) != null;
    }

    static boolean isField(String descriptor) {
        var types = new ArrayList<String>();
        return descriptor != null && type(descriptor, 0, types, false) == descriptor.length();
    }

    /** Parameter types of a method descriptor, or null when it is not a valid one. */
    static List<String> parameterTypes(String descriptor) {
        if (descriptor == null || !descriptor.startsWith("(")) return null;
        var types = new ArrayList<String>();
        int position = 1;
        while (position < descriptor.length() && descriptor.charAt(position) != ')') {
            position = type(descriptor, position, types, false);
            if (position < 0) return null;
        }
        if (position >= descriptor.length()) return null;
        var returnType = new ArrayList<String>();
        return type(descriptor, position + 1, returnType, true) == descriptor.length() ? types : null;
    }

    /** Appends the type starting at {@code position} and returns the position after it, or -1. */
    private static int type(String descriptor, int position, List<String> out, boolean voidAllowed) {
        int dimensions = 0;
        while (position < descriptor.length() && descriptor.charAt(position) == '[') {
            dimensions++;
            position++;
        }
        if (position >= descriptor.length()) return -1;
        String name;
        switch (descriptor.charAt(position)) {
            case 'Z' -> name = "boolean";
            case 'B' -> name = "byte";
            case 'C' -> name = "char";
            case 'S' -> name = "short";
            case 'I' -> name = "int";
            case 'J' -> name = "long";
            case 'F' -> name = "float";
            case 'D' -> name = "double";
            case 'V' -> {
                if (!voidAllowed || dimensions > 0) return -1;
                name = "void";
            }
            case 'L' -> {
                int end = descriptor.indexOf(';', position);
                if (end <= position + 1) return -1;
                name = descriptor.substring(position + 1, end).replace('/', '.');
                position = end;
            }
            default -> {
                return -1;
            }
        }
        out.add(name + "[]".repeat(dimensions));
        return position + 1;
    }
}
