package dev.pyrlyn.kmpgraal.runtime;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** Resource access that does not treat Native Image's resource URLs as filesystem paths. */
public final class NativeResources {
    private NativeResources() {}

    /**
     * Open an absolute classpath resource, e.g. /assets/model.bin.
     * Caller owns the stream and must close it. Native Image reachability metadata is app-owned.
     */
    public static InputStream open(Class<?> anchor, String absoluteName) throws IOException {
        Objects.requireNonNull(anchor, "anchor");
        validateName(absoluteName);
        InputStream stream = anchor.getResourceAsStream(absoluteName);
        if (stream == null) throw new FileNotFoundException("Classpath resource: " + absoluteName);
        return stream;
    }

    /**
     * Copy a resource to a uniquely owned temporary file, only when a file-based native API needs it.
     * A nonnegative explicit byte budget bounds the copy. Close the result to remove its file.
     * On failure, no partial output is retained unless the filesystem itself prevents cleanup.
     */
    public static MaterializedResource materialize(Class<?> anchor, String absoluteName, long maxBytes) throws IOException {
        if (maxBytes < 0) throw new IllegalArgumentException("maxBytes must be nonnegative");
        Path target = null;
        try (InputStream input = open(anchor, absoluteName)) {
            target = Files.createTempFile("kmp-graal-resource-", ".resource");
            try (var output = Files.newOutputStream(target)) {
                byte[] buffer = new byte[8192];
                long total = 0;
                for (int count; (count = input.read(buffer)) != -1;) {
                    if (count > maxBytes - total) throw new IOException("Resource exceeds byte budget: " + absoluteName);
                    output.write(buffer, 0, count);
                    total += count;
                }
            }
        } catch (IOException | RuntimeException | Error failure) {
            if (target != null) {
                try {
                    Files.deleteIfExists(target);
                } catch (IOException | RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
        return new MaterializedResource(target);
    }

    private static void validateName(String name) {
        Objects.requireNonNull(name, "absoluteName");
        if (!name.startsWith("/") || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Expected absolute classpath resource name");
        }
        for (String part : name.substring(1).split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new IllegalArgumentException("Invalid classpath resource segment");
            }
        }
    }
}
