package world.potato.mapartguard.db;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import world.potato.mapartguard.region.Application;
import world.potato.mapartguard.region.Bounds;
import world.potato.mapartguard.region.Preview;

public final class Database implements AutoCloseable {
    public record Original(int id, UUID owner, String author, long createdAt, String displayName) {}
    public record Archive(int mapId, String world, Bounds bounds, byte[] pixels, String metadata, String source) {}
    public record Selection(UUID owner, String name, String world, Bounds bounds, int x, int y, int z, long time) {}
    public record Submission(Application application, String error) {}
    public record Notification(long id, String message) {}
    public record Trust(UUID player, String name, long createdAt) {}

    final Connection connection;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("pmag-sqlite").factory());
    private volatile Map<Integer, Original> originals;
    private volatile Set<Integer> copies;
    private volatile List<Application> applications;
    private volatile Map<UUID, Set<UUID>> trusts;
    private volatile Map<UUID, List<Trust>> trustDetails;
    private volatile Set<Long> destroying;
    private volatile Set<Integer> blanked;

    public Database(Path path) throws SQLException, IOException, ClassNotFoundException {
        Class.forName("org.sqlite.JDBC");
        connection = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath());
        try {
            try (var statement = connection.createStatement();
                 var schema = Objects.requireNonNull(Database.class.getResourceAsStream("/schema.sql"))) {
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute("PRAGMA foreign_keys=ON");
                for (String sql : new String(schema.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!sql.isBlank()) statement.execute(sql);
                }
            }
            migratePreviews();
            loadCaches();
        } catch (SQLException | IOException | RuntimeException failure) {
            try {
                connection.close();
            } catch (SQLException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    private void migratePreviews() throws SQLException {
        transaction(() -> {
            try (var statement = connection.createStatement()) {
                int version;
                try (var row = statement.executeQuery("PRAGMA user_version")) {
                    version = row.next() ? row.getInt(1) : 0;
                }
                if (version > 2) throw new SQLException("Unsupported PotatoMapArtGuard database version " + version);
                if (version == 0) {
                    statement.execute("ALTER TABLE applications ADD COLUMN preview_state TEXT NOT NULL DEFAULT 'queued'");
                    statement.execute("ALTER TABLE applications ADD COLUMN preview_width INTEGER");
                    statement.execute("ALTER TABLE applications ADD COLUMN preview_height INTEGER");
                    statement.execute("ALTER TABLE applications ADD COLUMN preview_mode TEXT");
                    statement.execute("ALTER TABLE applications ADD COLUMN preview_millis INTEGER");
                }
                if (version < 2) {
                    statement.execute("ALTER TABLE trusts ADD COLUMN trusted_name TEXT");
                    statement.execute("PRAGMA user_version = 2");
                }
            }
            return null;
        });
    }

    void loadCaches() throws SQLException {
        try (var statement = connection.createStatement()) {
            var foundOriginals = new HashMap<Integer, Original>();
            try (var rows = statement.executeQuery("SELECT * FROM map_originals")) {
                while (rows.next()) {
                    var original = new Original(rows.getInt("map_id"), UUID.fromString(rows.getString("owner_uuid")),
                            rows.getString("owner_name"), rows.getLong("created_at"), rows.getString("display_name"));
                    foundOriginals.put(original.id(), original);
                }
            }
            originals = Map.copyOf(foundOriginals);
            var foundCopies = new HashSet<Integer>();
            try (var rows = statement.executeQuery("SELECT copy_map_id FROM map_copies")) {
                while (rows.next()) foundCopies.add(rows.getInt(1));
            }
            copies = Set.copyOf(foundCopies);
            var foundApplications = new java.util.ArrayList<Application>();
            try (var rows = statement.executeQuery("SELECT * FROM applications ORDER BY id")) {
                while (rows.next()) foundApplications.add(application(rows));
            }
            applications = List.copyOf(foundApplications);
            var foundTrusts = new HashMap<UUID, Set<UUID>>();
            var foundDetails = new HashMap<UUID, List<Trust>>();
            try (var rows = statement.executeQuery("SELECT owner_uuid, trusted_uuid, trusted_name, created_at FROM trusts ORDER BY created_at")) {
                while (rows.next()) {
                    var owner = UUID.fromString(rows.getString(1));
                    var player = UUID.fromString(rows.getString(2));
                    foundTrusts.computeIfAbsent(owner, key -> new HashSet<>()).add(player);
                    foundDetails.computeIfAbsent(owner, key -> new java.util.ArrayList<>())
                            .add(new Trust(player, rows.getString(3), rows.getLong(4)));
                }
            }
            foundTrusts.replaceAll((owner, entries) -> Set.copyOf(entries));
            trusts = Map.copyOf(foundTrusts);
            foundDetails.replaceAll((owner, entries) -> List.copyOf(entries));
            trustDetails = Map.copyOf(foundDetails);
            var operations = new HashSet<Long>();
            try (var rows = statement.executeQuery("SELECT application_id FROM destructions")) {
                while (rows.next()) operations.add(rows.getLong(1));
            }
            destroying = Set.copyOf(operations);
            var blankMaps = new HashSet<Integer>();
            try (var rows = statement.executeQuery("SELECT map_id FROM blanked_maps")) {
                while (rows.next()) blankMaps.add(rows.getInt(1));
            }
            blanked = Set.copyOf(blankMaps);
        }
    }

    private static Application application(ResultSet row) throws SQLException {
        return new Application(row.getLong("id"), UUID.fromString(row.getString("applicant_uuid")),
                row.getString("applicant_name"), row.getString("world"),
                new Bounds(row.getInt("min_x"), row.getInt("min_z"), row.getInt("max_x"), row.getInt("max_z")),
                row.getInt("pos1_x"), row.getInt("pos1_y"), row.getInt("pos1_z"),
                row.getString("status"), row.getLong("applied_at"),
                new Preview(row.getString("preview_state"), row.getString("image_path"), row.getString("thumb_path"),
                        nullableInt(row, "preview_width"), nullableInt(row, "preview_height"),
                        row.getString("preview_mode"), nullableLong(row, "preview_millis")),
                row.getString("display_name"), nullableLong(row, "reviewed_at"),
                row.getString("reviewer"), row.getString("reject_reason"));
    }

    private static Long nullableLong(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }

    private static Integer nullableInt(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }

    public Original original(int id) {
        return originals.get(id);
    }

    public boolean protectedMap(int id) {
        return originals.containsKey(id) || copies.contains(id);
    }

    public boolean destroying(long id) { return destroying.contains(id); }

    public boolean blanked(int mapId) { return blanked.contains(mapId); }

    public boolean clearingAt(String world, int x, int z) {
        return applications.stream().anyMatch(app -> destroying(app.id()) && app.world().equals(world) && app.bounds().contains(x, z));
    }

    public List<Application> applications() {
        return applications;
    }

    public Application application(long id) {
        return applications.stream().filter(entry -> entry.id() == id).findFirst().orElse(null);
    }

    public CompletableFuture<Void> updatePreview(long id, Preview preview) {
        return execute(() -> {
            try (var statement = connection.prepareStatement("""
                    UPDATE applications SET preview_state=?, image_path=?, thumb_path=?, preview_width=?,
                        preview_height=?, preview_mode=?, preview_millis=? WHERE id=?
                    """)) {
                statement.setString(1, preview.state());
                statement.setString(2, preview.image());
                statement.setString(3, preview.thumbnail());
                statement.setObject(4, preview.width());
                statement.setObject(5, preview.height());
                statement.setString(6, preview.mode());
                statement.setObject(7, preview.elapsedMillis());
                statement.setLong(8, id);
                statement.executeUpdate();
            }
            var existing = application(id);
            if (existing != null) replaceApplication(existing.withPreview(preview));
            return null;
        });
    }

    private void replaceApplication(Application changed) {
        applications = applications.stream().map(entry -> entry.id() == changed.id() ? changed : entry).toList();
    }

    public boolean authorized(UUID owner, UUID player) {
        return owner.equals(player) || trusts.getOrDefault(owner, Set.of()).contains(player);
    }

    public List<Trust> trustDetails(UUID owner) {
        return trustDetails.getOrDefault(owner, List.of());
    }

    public Set<UUID> trusting(UUID player) {
        var owners = new HashSet<UUID>();
        trusts.forEach((owner, entries) -> {
            if (entries.contains(player)) owners.add(owner);
        });
        return Set.copyOf(owners);
    }

    public CompletableFuture<String> changeTrust(UUID owner, UUID trusted, boolean add, int limit) {
        return changeTrust(owner, trusted, null, add, limit);
    }

    public CompletableFuture<String> changeTrust(UUID owner, UUID trusted, String name, boolean add, int limit) {
        return execute(() -> {
            if (owner.equals(trusted)) return "不能将自己加入信任列表。";
            Set<UUID> entries = trusts.getOrDefault(owner, Set.of());
            if (add && entries.contains(trusted)) return "该玩家已在信任列表中。";
            if (!add && !entries.contains(trusted)) return "该玩家不在信任列表中。";
            if (add && entries.size() >= limit) return "你已达到信任人数上限。";

            long now = System.currentTimeMillis();
            String sql = add ? "INSERT INTO trusts (owner_uuid,trusted_uuid,created_at,trusted_name) VALUES (?, ?, ?, ?)"
                    : "DELETE FROM trusts WHERE owner_uuid=? AND trusted_uuid=?";
            try (var statement = connection.prepareStatement(sql)) {
                statement.setString(1, owner.toString());
                statement.setString(2, trusted.toString());
                if (add) {
                    statement.setLong(3, now);
                    statement.setString(4, name);
                }
                statement.executeUpdate();
            }
            var updated = new HashMap<>(trusts);
            var changed = new HashSet<>(entries);
            if (add) changed.add(trusted);
            else changed.remove(trusted);
            updated.put(owner, Set.copyOf(changed));
            trusts = Map.copyOf(updated);
            var details = new HashMap<>(trustDetails);
            var ownerDetails = new java.util.ArrayList<>(trustDetails(owner));
            if (add) ownerDetails.add(new Trust(trusted, name, now));
            else ownerDetails.removeIf(entry -> entry.player().equals(trusted));
            details.put(owner, List.copyOf(ownerDetails));
            trustDetails = Map.copyOf(details);
            return add ? "已添加信任。" : "已取消信任。";
        });
    }

    public CompletableFuture<Boolean> name(long id, UUID owner, String name) {
        return execute(() -> {
            var app = application(id);
            if (app == null || !app.owner().equals(owner)) return false;
            try (var statement = connection.prepareStatement("UPDATE applications SET display_name=? WHERE id=?")) {
                statement.setString(1, name);
                statement.setLong(2, id);
                statement.executeUpdate();
            }
            replaceApplication(app.named(name));
            return true;
        });
    }

    public CompletableFuture<Boolean> registerOriginal(Original original, Archive archive) {
        return registerOriginal(original, archive, null);
    }

    public CompletableFuture<Boolean> registerOriginal(Original original, Archive archive, ArchiveStore.Written position) {
        return execute(() -> {
            if (protectedMap(original.id()) || blanked(original.id())
                    || position != null && clearingAt(position.world(), position.x(), position.z())) return false;
            transaction(() -> {
                try (var statement = connection.prepareStatement("INSERT INTO map_originals VALUES (?, ?, ?, ?, ?)")) {
                    statement.setInt(1, original.id());
                    statement.setString(2, original.owner().toString());
                    statement.setString(3, original.author());
                    statement.setLong(4, original.createdAt());
                    statement.setString(5, original.displayName());
                    statement.executeUpdate();
                }
                if (archive != null) {
                    writeArchive(archive, original.createdAt());
                    new ArchiveStore(this).writeJob(ArchiveStore.ArchiveJob.map(original.id(), "protect"));
                }
                if (position != null) new ArchiveStore(this).writeMap(position);
                return null;
            });
            var updated = new HashMap<>(originals);
            updated.put(original.id(), original);
            originals = Map.copyOf(updated);
            return true;
        });
    }

    public CompletableFuture<Void> registerCopy(int copyId, int sourceId, Archive archive, long now) {
        return registerCopy(copyId, sourceId, archive, now, null);
    }

    public CompletableFuture<Void> registerCopy(int copyId, int sourceId, Archive archive, long now, ArchiveStore.Written position) {
        return execute(() -> {
            if (blanked(sourceId) || new ArchiveStore(this).belongsToDestruction(sourceId)
                    || position != null && clearingAt(position.world(), position.x(), position.z())) {
                throw new IllegalArgumentException("该地图画正在销毁或已销毁。");
            }
            transaction(() -> {
                try (var statement = connection.prepareStatement("INSERT INTO map_copies VALUES (?, ?)")) {
                    statement.setInt(1, copyId);
                    statement.setInt(2, sourceId);
                    statement.executeUpdate();
                }
                if (archive != null) {
                    writeArchive(archive, now);
                    new ArchiveStore(this).writeJob(ArchiveStore.ArchiveJob.map(copyId, "copy"));
                }
                return null;
            });
            var updated = new HashSet<>(copies);
            updated.add(copyId);
            copies = Set.copyOf(updated);
            return null;
        });
    }

    private void writeArchive(Archive archive, long now) throws SQLException {
        try (var statement = connection.prepareStatement("""
                INSERT INTO map_archive (archive_key, map_id, world, min_x, min_z, max_x, max_z,
                    pixels, meta, source, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, "map:" + archive.mapId());
            statement.setInt(2, archive.mapId());
            statement.setString(3, archive.world());
            statement.setInt(4, archive.bounds().minX());
            statement.setInt(5, archive.bounds().minZ());
            statement.setInt(6, archive.bounds().maxX());
            statement.setInt(7, archive.bounds().maxZ());
            statement.setBytes(8, archive.pixels());
            statement.setString(9, archive.metadata());
            statement.setString(10, archive.source());
            statement.setLong(11, now);
            statement.executeUpdate();
        }
    }

    public CompletableFuture<Submission> submit(Selection selection, int maxRegions) {
        return submit(selection, maxRegions, false);
    }

    public CompletableFuture<Submission> submit(Selection selection, int maxRegions, boolean allowOverlap) {
        return execute(() -> {
            int count = 0;
            for (Application app : applications) {
                if (!app.protects()) continue;
                if (app.world().equals(selection.world()) && app.bounds().intersects(selection.bounds())
                        && (!allowOverlap || destroying(app.id()))) {
                    return new Submission(null, "选区与已有保护区域重叠。");
                }
                if (maxRegions != 0 && app.owner().equals(selection.owner())) count++;
            }
            if (maxRegions != 0 && count >= maxRegions) return new Submission(null, "你已达到地图画申请上限。");
            Application submitted = transaction(() -> insertSelection(selection));
            var updated = new java.util.ArrayList<>(applications);
            updated.add(submitted);
            applications = List.copyOf(updated);
            return new Submission(submitted, null);
        });
    }

    private Application insertSelection(Selection selection) throws SQLException {
        long id;
        try (var statement = connection.prepareStatement("""
                INSERT INTO applications (applicant_uuid, applicant_name, world, min_x, min_z, max_x, max_z,
                    pos1_x, pos1_y, pos1_z, status, applied_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'pending', ?) RETURNING id
                """)) {
            statement.setString(1, selection.owner().toString());
            statement.setString(2, selection.name());
            statement.setString(3, selection.world());
            bindBounds(statement, 4, selection.bounds());
            statement.setInt(8, selection.x());
            statement.setInt(9, selection.y());
            statement.setInt(10, selection.z());
            statement.setLong(11, selection.time());
            try (var result = statement.executeQuery()) {
                if (!result.next()) throw new SQLException("Application ID was not generated");
                id = result.getLong("id");
            }
        }
        try (var statement = connection.prepareStatement("""
                INSERT INTO regions (application_id, owner_uuid, world, min_x, min_z, max_x, max_z, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setLong(1, id);
            statement.setString(2, selection.owner().toString());
            statement.setString(3, selection.world());
            bindBounds(statement, 4, selection.bounds());
            statement.setLong(8, selection.time());
            statement.executeUpdate();
        }
        return new Application(id, selection.owner(), selection.name(), selection.world(), selection.bounds(),
                selection.x(), selection.y(), selection.z(), "pending", selection.time(), Preview.queued(),
                null, null, null, null);
    }

    private static void bindBounds(java.sql.PreparedStatement statement, int first, Bounds bounds) throws SQLException {
        statement.setInt(first, bounds.minX());
        statement.setInt(first + 1, bounds.minZ());
        statement.setInt(first + 2, bounds.maxX());
        statement.setInt(first + 3, bounds.maxZ());
    }

    public CompletableFuture<Boolean> cancelPending(long id) {
        return execute(() -> {
            Application app = application(id);
            if (app == null || !app.status().equals("pending") || destroying(id)) return false;
            transaction(() -> {
                try (var statement = connection.prepareStatement("DELETE FROM regions WHERE application_id=?")) {
                    statement.setLong(1, id);
                    statement.executeUpdate();
                }
                try (var statement = connection.prepareStatement("DELETE FROM applications WHERE id=? AND status='pending'")) {
                    statement.setLong(1, id);
                    if (statement.executeUpdate() != 1) throw new SQLException("Pending application changed during cancellation");
                }
                return null;
            });
            applications = applications.stream().filter(entry -> entry.id() != id).toList();
            return true;
        });
    }

    public CompletableFuture<Application> review(long id, String next, String reviewer, String note,
                                                  java.util.function.Function<Application, String> notification) {
        return review(id, next, reviewer, note, false, notification);
    }

    public CompletableFuture<Application> review(long id, String next, String reviewer, String note,
                                                  boolean requirePreview, java.util.function.Function<Application, String> notification) {
        return review(id, next, reviewer, note, requirePreview, false, notification);
    }

    public CompletableFuture<Application> review(long id, String next, String reviewer, String note,
                                                  boolean requirePreview, boolean generate,
                                                  java.util.function.Function<Application, String> notification) {
        return execute(() -> {
            Application app = application(id);
            if (app == null || !app.protects() || app.status().equals(next) || destroying(id)) return null;
            if (requirePreview && !app.preview().ready()) return null;
            boolean allowed = switch (next) {
                case "approved" -> !app.status().equals("approved");
                case "rejected" -> app.status().equals("pending");
                case "unlocked" -> true;
                default -> false;
            };
            if (!allowed) return null;
            long now = System.currentTimeMillis();
            transaction(() -> {
                try (var statement = connection.prepareStatement("""
                        UPDATE applications SET status=?, reviewed_at=?, reviewer=?, reject_reason=? WHERE id=?
                        """)) {
                    statement.setString(1, next);
                    statement.setLong(2, now);
                    statement.setString(3, reviewer);
                    statement.setString(4, note);
                    statement.setLong(5, id);
                    statement.executeUpdate();
                }
                if (next.equals("unlocked")) {
                    try (var statement = connection.prepareStatement("DELETE FROM regions WHERE application_id=?")) {
                        statement.setLong(1, id);
                        statement.executeUpdate();
                    }
                }
                if (generate && next.equals("approved")) {
                    try (var statement = connection.prepareStatement("INSERT OR IGNORE INTO generations(application_id) VALUES (?)")) {
                        statement.setLong(1, id);
                        statement.executeUpdate();
                    }
                }
                String message = notification.apply(app);
                if (message != null) {
                    try (var statement = connection.prepareStatement("""
                            INSERT INTO pending_notifications (player_uuid,message,created_at) VALUES (?,?,?)
                            """)) {
                        statement.setString(1, app.owner().toString());
                        statement.setString(2, message);
                        statement.setLong(3, System.currentTimeMillis());
                        statement.executeUpdate();
                    }
                }
                return null;
            });
            var changed = app.reviewed(next, now, reviewer, note);
            replaceApplication(changed);
            return changed;
        });
    }

    public CompletableFuture<List<Notification>> notifications(UUID player) {
        return execute(() -> {
            try (var statement = connection.prepareStatement("""
                    SELECT id,message FROM pending_notifications WHERE player_uuid=? AND delivered_at IS NULL ORDER BY id
                    """)) {
                statement.setString(1, player.toString());
                try (var rows = statement.executeQuery()) {
                    var notifications = new java.util.ArrayList<Notification>();
                    while (rows.next()) notifications.add(new Notification(rows.getLong(1), rows.getString(2)));
                    return List.copyOf(notifications);
                }
            }
        });
    }

    public CompletableFuture<Void> acknowledge(List<Notification> notifications) {
        return execute(() -> {
            try (var statement = connection.prepareStatement("UPDATE pending_notifications SET delivered_at=? WHERE id=?")) {
                for (Notification notification : notifications) {
                    statement.setLong(1, System.currentTimeMillis());
                    statement.setLong(2, notification.id());
                    statement.addBatch();
                }
                statement.executeBatch();
            }
            return null;
        });
    }

    @FunctionalInterface
    interface Write<T> {
        T run() throws SQLException;
    }

    <T> CompletableFuture<T> execute(Write<T> write) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return write.run();
            } catch (SQLException failure) {
                throw new java.util.concurrent.CompletionException(failure);
            }
        }, writer);
    }

    <T> T transaction(Write<T> write) throws SQLException {
        connection.setAutoCommit(false);
        try {
            T result = write.run();
            connection.commit();
            return result;
        } catch (SQLException | RuntimeException failure) {
            try {
                connection.rollback();
            } catch (SQLException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            throw failure;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    @Override
    public void close() throws SQLException {
        writer.shutdown();
        try {
            if (!writer.awaitTermination(10, TimeUnit.SECONDS)) {
                throw new SQLException("SQLite writer did not finish during shutdown");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SQLException("Interrupted while stopping SQLite writer", interrupted);
        }
        connection.close();
    }
}
