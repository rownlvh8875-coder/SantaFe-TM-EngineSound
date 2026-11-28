package kr.tm.enginesound;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** A read-only asset provider for the isolated e-ASD renderer. */
public final class EasdAssets implements Closeable {
    private final ZipFile pack;

    public EasdAssets(File file) throws IOException {
        pack = new ZipFile(file);
    }

    public EasdAssets getAssets() {
        return this;
    }

    public InputStream open(String name) throws IOException {
        if (!name.matches("(?:[a-z0-9_]+/)?(?:[a-z0-9_]+\\.pcm|index\\.txt)")) {
            throw new IOException("Invalid engine asset name");
        }
        ZipEntry entry = pack.getEntry("assets/" + name);
        if (entry == null || entry.getSize() <= 0 || entry.getSize() > 400000) {
            throw new IOException("Missing or invalid asset: " + name);
        }
        return pack.getInputStream(entry);
    }

    @Override public void close() throws IOException {
        pack.close();
    }
}
