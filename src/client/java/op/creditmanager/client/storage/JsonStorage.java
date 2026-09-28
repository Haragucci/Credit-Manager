package op.creditmanager.client.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import op.creditmanager.client.CreditManagerClient;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

public class JsonStorage {
    private static final long MAX_JSON_BYTES = 67_108_864L;

    public record LoadResult<T>(T value, boolean missing, boolean recoveryRequired) { }

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .serializeNulls()
            .create();

    private static final ReadWriteLock LOCK = new ReentrantReadWriteLock();

    public static <T> LoadResult<T> load(Path path, Type type, T defaultValue) {
        LOCK.readLock().lock();
        try {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                return new LoadResult<>(defaultValue, true, false);
            }
            BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!before.isRegularFile() || before.size() > MAX_JSON_BYTES) {
                throw new IOException("JSON path is not a supported regular file");
            }
            byte[] bytes;
            try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes((int) MAX_JSON_BYTES + 1);
            }
            BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (bytes.length > MAX_JSON_BYTES || !after.isRegularFile() || before.size() != after.size()
                    || !before.lastModifiedTime().equals(after.lastModifiedTime())
                    || !Objects.equals(before.fileKey(), after.fileKey())) {
                throw new IOException("JSON file changed during read");
            }
            String json = new String(bytes, StandardCharsets.UTF_8);
            T result = GSON.fromJson(json, type);
            if (result == null) {
                CreditManagerClient.LOGGER.error("Corrupted JSON root in file: {}", path);
                DataHealth.reportRecoveryRequired(path, createBackup(path));
                return new LoadResult<>(defaultValue, false, true);
            }
            return new LoadResult<>(result, false, false);
        } catch (IOException e) {
            CreditManagerClient.LOGGER.error("Failed to load file: " + path, e);
            DataHealth.reportRecoveryRequired(path, createBackup(path));
            return new LoadResult<>(defaultValue, false, true);
        } catch (Exception e) {
            CreditManagerClient.LOGGER.error("Corrupted JSON file: " + path + " - preserving backup and requiring recovery", e);
            DataHealth.reportRecoveryRequired(path, createBackup(path));
            return new LoadResult<>(defaultValue, false, true);
        } finally {
            LOCK.readLock().unlock();
        }
    }

    public static boolean save(Path path, Object data) {
        LOCK.writeLock().lock();
        try {
            String json = GSON.toJson(data);
            new DurableFileOps().publish(path, json.getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (IOException e) {
            CreditManagerClient.LOGGER.error("Failed to save file: " + path, e);
            return false;
        } finally {
            LOCK.writeLock().unlock();
        }
    }

    public static boolean createBackup(Path path) {
        try {
            if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                Path backup = FileManager.getBackupFile(path.getFileName().toString());
                Path parent = backup.getParent();
                if (parent != null) Files.createDirectories(parent);
                new DurableFileOps().copyNewVerified(path, backup);
                CreditManagerClient.LOGGER.info("Created backup: " + backup);
                return true;
            }
        } catch (IOException e) {
            CreditManagerClient.LOGGER.error("Failed to create backup for: " + path, e);
        }
        return false;
    }
}
