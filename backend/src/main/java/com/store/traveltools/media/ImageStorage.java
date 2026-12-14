package com.store.traveltools.media;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

// Keeps uploaded images as files in one directory (app.media.dir; a Docker volume in production). The database
// stores only a file's name; MediaUrls turns it into a URL and MediaWebConfig serves the directory at /media.
//
// Files are never overwritten or deleted once their transaction has committed: every upload gets a new random
// name, and an image removed from a product or category keeps its file, because orders placed earlier still show
// it. Removing unused files is left to a cleanup job (Phase 8 in PROJECT.md).
@Component
public class ImageStorage {

    private static final Logger log = LoggerFactory.getLogger(ImageStorage.class);

    private final Path directory;

    // Fails, and with it the application's startup, if images can't be stored: a wrong MEDIA_DIR or a volume with
    // the wrong owner should show up at deployment, not at an admin's first upload.
    public ImageStorage(@Value("${app.media.dir}") Path directory) {
        this.directory = directory.toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.directory);
            // Really writes a file: Files.isWritable only looks at permissions, which misses e.g. a full disk.
            Path probe = Files.createTempFile(this.directory, ".write-check-", null);
            try {
                Files.write(probe, new byte[] {1});
            } finally {
                Files.deleteIfExists(probe);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(
                    "The image directory " + this.directory + " (app.media.dir / MEDIA_DIR) is not writable.", e);
        }
    }

    // Writes the image under a new name and returns that name. Must run inside the transaction that stores the name:
    // if that transaction rolls back, the file is deleted again, so a failed change leaves no file behind. If its
    // outcome is unknown (a commit that failed part way), the file is kept - the name may be in the database.
    public String store(byte[] content, ImageType type) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("Images must be stored inside a transaction.");
        }
        String file = UUID.randomUUID() + "." + type.extension();
        Path path = directory.resolve(file);
        try {
            // CREATE_NEW fails rather than replace an existing file. The name is random and only becomes known to
            // anyone when the transaction commits, so a file still being written is never served.
            Files.write(path, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (FileAlreadyExistsException e) {
            // Practically impossible with a random UUID - and the existing file is someone else's, so it stays.
            throw new UncheckedIOException("An image named " + file + " already exists.", e);
        } catch (IOException e) {
            delete(path);
            throw new UncheckedIOException("Could not store image " + file, e);
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    delete(path);
                } else if (status == STATUS_UNKNOWN) {
                    log.warn("Transaction outcome unknown; keeping image {} (it may be referenced).", file);
                }
            }
        });
        return file;
    }

    private static void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("Could not delete image {}; it is left as an unused file.", path.getFileName(), e);
        }
    }
}
