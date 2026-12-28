/*
 * Copyright (c) 2026 Helmut Neemann, Digital Next contributors
 * Use of this source code is governed by the GPL v3 license
 * that can be found in the LICENSE file.
 */
package de.neemann.digital.next;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.Arrays;
import java.util.UUID;

/**
 * Writes a file so that a crash or a full disk never leaves a half-written file:
 * the content goes to a temporary file in the same folder, is flushed to the disk and
 * then replaces the target in one step. Auto save writes often, so this matters more
 * than for a manual save. The bytes are the same as with a direct write.
 */
public final class SafeFile {
    /** On Windows a virus scanner, the search indexer or a sync client may hold the file for a moment. */
    private static final int MOVE_ATTEMPTS = 5;

    /**
     * Writes the content of a file to a stream.
     */
    public interface Content {
        /**
         * Writes the content
         *
         * @param out the stream; the content may close it
         * @throws IOException IOException
         */
        void writeTo(OutputStream out) throws IOException;
    }

    private SafeFile() {
    }

    /**
     * Writes the file. A symbolic link stays a link; its target gets the new content.
     * An existing file keeps its POSIX permissions. A read-only file is not replaced.
     *
     * @param target  the file to write
     * @param content the content
     * @return the written bytes
     * @throws IOException IOException
     */
    public static byte[] write(File target, Content content) throws IOException {
        return write(target, content, null);
    }

    /**
     * Like {@link #write(File, Content)}, but only if the file still has the expected content.
     * The last comparison is directly before each attempt to replace the file. A write by another program
     * in between is still possible, but only within that moment.
     *
     * @param target   the file to write
     * @param content  the content
     * @param expected the content that may be replaced, null to replace any content
     * @return the written bytes, or null if another program changed or deleted the file
     * @throws IOException IOException
     */
    public static byte[] write(File target, Content content, byte[] expected) throws IOException {
        if (expected != null && !hasContent(target, expected))
            return null;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        content.writeTo(bytes);
        byte[] written = bytes.toByteArray();

        Path path = target.toPath().toAbsolutePath();
        if (Files.isSymbolicLink(path))
            path = path.toRealPath();
        if (Files.exists(path) && !Files.isWritable(path))
            throw new AccessDeniedException(path.toString(), null, "read-only");
        Path tmp = path.resolveSibling("." + path.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buf = ByteBuffer.wrap(written);
                while (buf.hasRemaining())
                    ch.write(buf);
                ch.force(true);
            }
            copyPermissions(path, tmp);
            return replace(tmp, path, expected) ? written : null;
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException e) {
                // keep the original exception; a left-over hidden temporary file does no harm
            }
        }
    }

    /**
     * Compares the bytes, because a file can change and keep its size and modification time.
     *
     * @param file     the file
     * @param expected the expected content
     * @return true if the file exists and has this content
     * @throws IOException IOException
     */
    static boolean hasContent(File file, byte[] expected) throws IOException {
        return file.exists() && Arrays.equals(Files.readAllBytes(file.toPath()), expected);
    }

    /**
     * Replaces the file. Another program can hold the file and change it before the next
     * attempt, so each attempt compares the content again.
     *
     * @param tmp      the file with the new content
     * @param path     the file to replace
     * @param expected the content that may be replaced, null to replace any content
     * @return false if the file does not have the expected content
     * @throws IOException IOException
     */
    static boolean replace(Path tmp, Path path, byte[] expected) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                if (expected != null && !hasContent(path.toFile(), expected))
                    return false;
                try {
                    Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
                }
                return true;
            } catch (FileSystemException e) {
                if (attempt >= MOVE_ATTEMPTS)
                    throw e;
                try {
                    Thread.sleep(50L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    private static void copyPermissions(Path from, Path to) throws IOException {
        if (!Files.exists(from))
            return;
        PosixFileAttributeView src = Files.getFileAttributeView(from, PosixFileAttributeView.class);
        PosixFileAttributeView dst = Files.getFileAttributeView(to, PosixFileAttributeView.class);
        if (src != null && dst != null)
            dst.setPermissions(src.readAttributes().permissions());
    }
}
