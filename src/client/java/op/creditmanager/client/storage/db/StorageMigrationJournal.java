package op.creditmanager.client.storage.db;

import com.google.gson.Gson;
import op.creditmanager.client.storage.DurableFileOps;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

final class StorageMigrationJournal {
    private static final Gson GSON = new Gson();
    private static final int MAX_BYTES = 32 * 1024;
    private final Path path;
    private final DurableFileOps files = new DurableFileOps();

    StorageMigrationJournal(Path sourceRoot) {
        path = sourceRoot.resolve("recovery").resolve("storage-path-migration-journal.json");
    }

    State read() throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > MAX_BYTES) {
            throw new IOException("Storage migration journal is unsafe or oversized");
        }
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw new IOException("Storage migration journal is oversized");
            State state = GSON.fromJson(new String(bytes, StandardCharsets.UTF_8), State.class);
            if (state == null || state.phase() == null || state.source() == null || state.target() == null
                    || state.sourceHash() == null || state.id() == null) {
                throw new IOException("Storage migration journal is incomplete");
            }
            return state;
        } catch (RuntimeException exception) {
            throw new IOException("Storage migration journal is invalid", exception);
        }
    }

    State begin(Path sourceRoot, Path targetRoot) throws IOException {
        State existing = read();
        if (existing != null) {
            if (existing.phase() != Phase.DONE) {
                throw new IOException("An interrupted storage migration must be resolved before starting another one");
            }
            Path archived = path.resolveSibling(path.getFileName() + ".done-" + UUID.randomUUID());
            Files.move(path, archived);
        }
        State state = new State(UUID.randomUUID().toString(), Phase.PREPARED,
                sourceRoot.toAbsolutePath().normalize().toString(), targetRoot.toAbsolutePath().normalize().toString(),
                digest(sourceRoot.resolve("creditmanager.mv.db")), null, null);
        write(state);
        return state;
    }

    State markPublished(State prepared, Path sourceRoot, Path targetRoot) throws IOException {
        if (prepared.phase() != Phase.PREPARED
                || !Files.isRegularFile(sourceRoot.resolve("creditmanager.mv.db"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Storage migration source is unavailable before publish confirmation");
        }
        State published = new State(prepared.id(), Phase.TARGET_PUBLISHED, prepared.source(), prepared.target(),
                prepared.sourceHash(), digest(targetRoot.resolve("creditmanager.mv.db")),
                digest(targetRoot.resolve("storage_identity.json")));
        write(published);
        return published;
    }

    boolean reusable(State state, Path sourceRoot, Path targetRoot) throws IOException {
        return state != null && state.phase() == Phase.TARGET_PUBLISHED
                && sourceRoot.toAbsolutePath().normalize().toString().equals(state.source())
                && targetRoot.toAbsolutePath().normalize().toString().equals(state.target())
                && state.targetHash() != null && state.sidecarHash() != null
                && Files.isRegularFile(sourceRoot.resolve("creditmanager.mv.db"), LinkOption.NOFOLLOW_LINKS)
                && Files.isRegularFile(targetRoot.resolve("creditmanager.mv.db"), LinkOption.NOFOLLOW_LINKS)
                && state.sidecarHash().equals(digest(targetRoot.resolve("storage_identity.json")));
    }

    void markCommitted(Path sourceRoot, Path targetRoot) throws IOException {
        State state = read();
        if (!reusable(state, sourceRoot, targetRoot)) throw new IOException("Published storage migration changed before config commit");
        write(new State(state.id(), Phase.DONE, state.source(), state.target(), state.sourceHash(),
                state.targetHash(), state.sidecarHash()));
    }

    private void write(State state) throws IOException {
        byte[] bytes = GSON.toJson(state).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("Storage migration journal exceeds size limit");
        files.publish(path, bytes);
        State verified = read();
        if (verified == null || !state.equals(verified)) throw new IOException("Storage migration journal publish failed verification");
    }

    private String digest(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Storage migration artifact is missing or unsafe");
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) hash.update(buffer, 0, count);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IOException("SHA-256 is unavailable", exception);
        }
    }

    enum Phase { PREPARED, TARGET_PUBLISHED, DONE }
    record State(String id, Phase phase, String source, String target, String sourceHash,
                 String targetHash, String sidecarHash) { }
}
