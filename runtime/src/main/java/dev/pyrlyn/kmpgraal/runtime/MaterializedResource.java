package dev.pyrlyn.kmpgraal.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** A caller-owned temporary resource file. Close after native code is finished using the path. */
public final class MaterializedResource implements AutoCloseable {
    private final Path path;
    private boolean closed;

    MaterializedResource(Path path) {
        this.path = path;
    }

    /** Valid until close; the caller must not move the file or use it concurrently with close. */
    public synchronized Path path() {
        if (closed) throw new IllegalStateException("Resource file already closed");
        return path;
    }

    /** Idempotent; after a deletion failure the caller may retry close. */
    @Override
    public synchronized void close() throws IOException {
        if (!closed) {
            Files.deleteIfExists(path);
            closed = true;
        }
    }
}
