package fixture.library;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Stands for a third-party library that works with files in every way the JDK offers. */
public final class FakeFiles {

    private FakeFiles() {
    }

    public static void read(Path file) throws IOException {
        Files.readString(file);
    }

    public static void readChannel(Path file) throws IOException {
        FileChannel.open(file, StandardOpenOption.READ).close();
    }

    public static void readRandomAccess(Path file) throws IOException {
        new RandomAccessFile(file.toFile(), "r").close();
    }

    public static void list(Path file) throws IOException {
        file.getParent().toFile().list();
    }

    public static void write(Path file) throws IOException {
        Files.writeString(file, "x");
    }

    public static void append(Path file) throws IOException {
        Files.writeString(file, "x", StandardOpenOption.APPEND);
    }

    public static void writeStream(Path file) throws IOException {
        new FileOutputStream(file.toFile()).close();
    }

    public static void writeRandomAccess(Path file) throws IOException {
        new RandomAccessFile(file.toFile(), "rw").close();
    }

    public static void copy(Path file) throws IOException {
        Files.delete(Files.copy(file, Path.of(file + ".copy")));
    }

    public static void move(Path file) throws IOException {
        Files.move(file, Path.of(file + ".moved"));
        Files.move(Path.of(file + ".moved"), file);
    }

    public static void delete(Path file) throws IOException {
        Files.delete(file);
        Files.createFile(file);
    }

    public static void createDirectory(Path file) throws IOException {
        Files.delete(Files.createDirectory(Path.of(file + ".directory")));
    }

    /** The older java.io.File does not go through java.nio.file. */
    public static void deleteOldStyle(Path file) throws IOException {
        file.toFile().delete();
        file.toFile().createNewFile();
    }

    public static void renameOldStyle(Path file) throws IOException {
        File other = new File(file + ".renamed");
        file.toFile().renameTo(other);
        other.renameTo(file.toFile());
    }
}
