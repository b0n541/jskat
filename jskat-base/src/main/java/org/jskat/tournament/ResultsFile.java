package org.jskat.tournament;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.OptionalLong;
import java.util.Set;

import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/** Closing even an unrelated descriptor may release this process's POSIX lock.
 * Reserve the file before opening any coordinator channel, including readers. */
final class ResultsFile implements AutoCloseable {
    private static final Set<Path> OPEN = new HashSet<>();
    private final Path path;
    final FileChannel channel;

    private ResultsFile(Path path, FileChannel channel) {
        this.path = path;
        this.channel = channel;
    }

    static synchronized ResultsFile open(Path folder, OpenOption... options) throws IOException {
        var path = folder.resolve("results.jsonl");
        var mode = Set.of(options);
        if (!mode.contains(CREATE_NEW)) {
            for (var existing : OPEN) {
                if (Files.isSameFile(path, existing)) throw locked(folder, null);
            }
        }
        var channel = FileChannel.open(path, mode);
        try {
            // The exclusive lock lasts until close(), including validation and repair.
            if (mode.contains(WRITE) && channel.tryLock() == null) throw locked(folder, null);
            OPEN.add(path);
            return new ResultsFile(path, channel);
        } catch (IOException | RuntimeException failure) {
            channel.close();
            if (failure instanceof OverlappingFileLockException) throw locked(folder, failure);
            throw failure;
        }
    }

    private static IOException locked(Path folder, Exception cause) {
        return new IOException("Tournament already locked: " + folder, cause);
    }

    @Override public void close() throws IOException {
        synchronized (ResultsFile.class) {
            try {
                channel.close();
            } finally {
                OPEN.remove(path);
            }
        }
    }

    static class Disk {
        OptionalLong availableBytes(Path folder) {
            return TournamentWorkload.availableBytes(folder);
        }

        void append(FileChannel channel, ByteBuffer bytes) throws IOException {
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
            channel.force(true);
        }
    }
}
