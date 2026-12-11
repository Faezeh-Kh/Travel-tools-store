package com.store.traveltools.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

// ImageStorage on its own, in a temporary directory. The transaction is simulated the way Spring's transaction
// managers drive it: synchronization is started, and at the end every registered synchronization hears the outcome.
class ImageStorageTest {

    @TempDir
    private Path directory;

    @AfterEach
    void endSimulatedTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    private static void beginTransaction() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }

    private static void completeTransaction(int status) {
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCompletion(status);
        }
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    private long fileCount() throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.count();
        }
    }

    @Test
    void createsTheDirectory_whenItDoesNotExistYet() throws IOException {
        Path nested = directory.resolve("media/images");

        new ImageStorage(nested);

        assertThat(nested).isDirectory();
    }

    @Test
    void theStartupWriteCheck_leavesNoFileBehind() throws IOException {
        new ImageStorage(directory);

        assertThat(fileCount()).isZero();
    }

    @Test
    void aDirectoryThatIsNotWritable_failsAtStartup_namingTheDirectory() throws IOException {
        Path readOnly = Files.createDirectory(directory.resolve("read-only"));
        Runnable restorePermissions = denyWriting(readOnly);
        try {
            assertThatThrownBy(() -> new ImageStorage(readOnly))
                    .isInstanceOf(UncheckedIOException.class)
                    .hasMessageContaining(readOnly.toString())
                    .hasMessageContaining("MEDIA_DIR");
        } finally {
            restorePermissions.run();
        }
    }

    @Test
    void aPathThatIsAFile_failsAtStartup() throws IOException {
        Path file = Files.createFile(directory.resolve("not-a-directory"));

        assertThatThrownBy(() -> new ImageStorage(file))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining(file.toString());
    }

    // Windows ignores the read-only flag on directories, so there an access rule denies creating files. Returns
    // what undoes the change, without which the temporary directory couldn't be cleaned up.
    private static Runnable denyWriting(Path path) throws IOException {
        AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (acl == null) {
            assertThat(path.toFile().setWritable(false)).isTrue();
            return () -> path.toFile().setWritable(true);
        }
        List<AclEntry> original = acl.getAcl();
        List<AclEntry> denied = new ArrayList<>(original);
        denied.addFirst(AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(acl.getOwner())
                .setPermissions(AclEntryPermission.ADD_FILE).build());
        acl.setAcl(denied);
        return () -> {
            try {
                acl.setAcl(original);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
    }

    @Test
    void store_writesTheBytesUnderANewRandomName_withTheTypesExtension() throws IOException {
        ImageStorage storage = new ImageStorage(directory);
        byte[] png = TestImages.png(5, 5);
        beginTransaction();

        String first = storage.store(png, ImageType.PNG);
        String second = storage.store(png, ImageType.PNG);
        String webp = storage.store(TestImages.webpLossy(), ImageType.WEBP);

        assertThat(first).matches("[0-9a-f-]{36}\\.png").isNotEqualTo(second);
        assertThat(webp).endsWith(".webp");
        assertThat(directory.resolve(first)).hasBinaryContent(png);
        assertThat(directory.resolve(second)).hasBinaryContent(png);
    }

    @Test
    void aCommittedTransaction_keepsTheFile() throws IOException {
        ImageStorage storage = new ImageStorage(directory);
        beginTransaction();
        String file = storage.store(TestImages.png(5, 5), ImageType.PNG);

        completeTransaction(TransactionSynchronization.STATUS_COMMITTED);

        assertThat(directory.resolve(file)).exists();
    }

    @Test
    void aRolledBackTransaction_deletesTheFilesItStored() throws IOException {
        ImageStorage storage = new ImageStorage(directory);
        beginTransaction();
        String first = storage.store(TestImages.png(5, 5), ImageType.PNG);
        String second = storage.store(TestImages.jpeg(5, 5), ImageType.JPEG);

        completeTransaction(TransactionSynchronization.STATUS_ROLLED_BACK);

        assertThat(directory.resolve(first)).doesNotExist();
        assertThat(directory.resolve(second)).doesNotExist();
    }

    // E.g. the connection broke during COMMIT: the name may or may not be in the database, so the file stays.
    @Test
    void anUnknownTransactionOutcome_keepsTheFile() throws IOException {
        ImageStorage storage = new ImageStorage(directory);
        beginTransaction();
        String file = storage.store(TestImages.png(5, 5), ImageType.PNG);

        completeTransaction(TransactionSynchronization.STATUS_UNKNOWN);

        assertThat(directory.resolve(file)).exists();
    }

    // Without a transaction nobody would delete the file if the change failed. Spring also starts synchronization
    // without a transaction (propagation SUPPORTS), and a transaction manager may run without synchronization: both
    // halves are needed.
    @ParameterizedTest
    @CsvSource({"false, false", "true, false", "false, true"})
    void storingWithoutASynchronizedTransaction_isRefused_andWritesNothing(boolean transaction,
            boolean synchronization) throws IOException {
        ImageStorage storage = new ImageStorage(directory);
        TransactionSynchronizationManager.setActualTransactionActive(transaction);
        if (synchronization) {
            TransactionSynchronizationManager.initSynchronization();
        }

        assertThatThrownBy(() -> storage.store(TestImages.png(5, 5), ImageType.PNG))
                .isInstanceOf(IllegalStateException.class);
        assertThat(fileCount()).isZero();
    }

    // The directory disappeared (e.g. an unmounted volume) and a plain file is in its place: the write fails with an
    // error (a 500 for the request, whose transaction then rolls back) and leaves nothing behind.
    @Test
    void aFailingWrite_isReported_andLeavesNoFile() throws IOException {
        Path media = directory.resolve("media");
        ImageStorage storage = new ImageStorage(media);
        Files.delete(media);
        Files.writeString(media, "not a directory");
        beginTransaction();

        assertThatThrownBy(() -> storage.store(TestImages.png(5, 5), ImageType.PNG))
                .isInstanceOf(UncheckedIOException.class);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
        assertThat(media).isRegularFile().hasContent("not a directory");
    }
}
