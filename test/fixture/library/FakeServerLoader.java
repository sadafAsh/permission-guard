package fixture.library;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Stands for a web server's class loader, which opens files itself to find classes. */
public final class FakeServerLoader extends ClassLoader {

    private final Path file;

    public FakeServerLoader(Path file) {
        this.file = file;
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        try {
            throw new ClassNotFoundException(name + ", read " + Files.readAllBytes(file).length);
        } catch (IOException e) {
            throw new ClassNotFoundException(name, e);
        }
    }

    /** Not for loading, so it is a file read like any other. */
    public int size() throws IOException {
        return Files.readAllBytes(file).length;
    }
}
