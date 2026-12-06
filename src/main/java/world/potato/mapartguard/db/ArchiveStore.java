package world.potato.mapartguard.db;

import com.google.gson.Gson;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import world.potato.mapartguard.region.Application;
import world.potato.mapartguard.region.Bounds;

public final class ArchiveStore {
    public record Written(int id, String world, int x, int z, UUID owner, Long applicationId) {}
    public record MapIdentity(Written written, int scale, boolean locked, Database.Original original, Integer source) {}
    public record Image(MapIdentity identity, byte[] pixels) {}
    public record Area(String world, Bounds bounds, int minY, int maxY) {}
    public record ArchiveInfo(long id, Integer mapId, Area area, String metadata, String source,
                              long createdAt, boolean structure, int images) {}
    public record Snapshot(ArchiveInfo info, byte[] blocks, List<Image> images) {}
    public record Destruction(long id, Long archiveId) {}
    public record Delivery(long applicationId, int mapId, Database.Original original) {}
    public record ArchiveJob(String key, Integer mapId, String world, Bounds bounds, String source, String metadata) {
        public static ArchiveJob map(int id, String source) {
            return new ArchiveJob("map:" + id + ":" + source, id, null, null, source, null);
        }

        public static ArchiveJob area(String world, Bounds bounds, String source, String metadata) {
            return new ArchiveJob("area:" + world + ":" + bounds.minX() + ":" + bounds.minZ() + ":" + source,
                    null, world, bounds, source, metadata);
        }

        public static ArchiveJob tile(int id, Area area, Application app) {
            return new ArchiveJob("map:" + id + ":approve", id, area.world(), area.bounds(), "approve", JSON.toJson(app));
        }
    }
    private static final Gson JSON = new Gson();
    private final Database db;

    public ArchiveStore(Database db) {
        this.db = db;
    }

    public CompletableFuture<Void> register(Written map) {
        return register(map, false);
    }

    public CompletableFuture<Void> register(Written map, boolean archive) {
        return db.execute(() -> {
            if (!db.blanked(map.id())) db.transaction(() -> {
                writeMap(map);
                if (archive) writeJob(ArchiveJob.map(map.id(), "map_write_success"));
                return null;
            });
            return null;
        });
    }

    void writeJob(ArchiveJob job) throws SQLException {
        try (var statement = db.connection.prepareStatement("INSERT OR IGNORE INTO archive_jobs(job_key,payload) VALUES (?,?)")) {
            statement.setString(1, job.key());
            statement.setString(2, JSON.toJson(job));
            statement.executeUpdate();
        }
    }

    public CompletableFuture<Void> queue(ArchiveJob job) {
        return db.execute(() -> {
            writeJob(job);
            return null;
        });
    }

    public CompletableFuture<Void> finish(ArchiveJob job) {
        return db.execute(() -> {
            try (var statement = db.connection.prepareStatement("DELETE FROM archive_jobs WHERE job_key=?")) {
                statement.setString(1, job.key());
                statement.executeUpdate();
            }
            return null;
        });
    }

    public CompletableFuture<List<ArchiveJob>> archiveJobs() {
        return db.execute(() -> {
            try (var statement = db.connection.createStatement();
                 var rows = statement.executeQuery("SELECT payload FROM archive_jobs ORDER BY rowid")) {
                var found = new ArrayList<ArchiveJob>();
                while (rows.next()) found.add(JSON.fromJson(rows.getString(1), ArchiveJob.class));
                return List.copyOf(found);
            }
        });
    }

    void writeMap(Written map) throws SQLException {
        try (var statement = db.connection.prepareStatement("""
                INSERT INTO written_maps(map_id,world,center_x,center_z,owner_uuid,application_id,created_at)
                VALUES (?,?,?,?,?,?,?) ON CONFLICT(map_id) DO UPDATE SET
                  owner_uuid=coalesce(written_maps.owner_uuid,excluded.owner_uuid),
                  application_id=coalesce(written_maps.application_id,excluded.application_id)
                """)) {
            statement.setInt(1, map.id());
            statement.setString(2, map.world());
            statement.setInt(3, map.x());
            statement.setInt(4, map.z());
            statement.setString(5, map.owner() == null ? null : map.owner().toString());
            statement.setObject(6, map.applicationId());
            statement.setLong(7, System.currentTimeMillis());
            statement.executeUpdate();
        }
    }

    public CompletableFuture<Written> written(int id) {
        return db.execute(() -> {
            try (var statement = db.connection.prepareStatement("SELECT * FROM written_maps WHERE map_id=?")) {
                statement.setInt(1, id);
                try (var row = statement.executeQuery()) {
                    return row.next() ? readWritten(row) : null;
                }
            }
        });
    }

    private Written readWritten(ResultSet row) throws SQLException {
        String owner = row.getString("owner_uuid");
        return new Written(row.getInt("map_id"), row.getString("world"), row.getInt("center_x"),
                row.getInt("center_z"), owner == null ? null : UUID.fromString(owner), longOrNull(row, "application_id"));
    }

    public CompletableFuture<Integer> source(int mapId) {
        return db.execute(() -> {
            try (var statement = db.connection.prepareStatement("SELECT source_map_id FROM map_copies WHERE copy_map_id=?")) {
                statement.setInt(1, mapId);
                try (var rows = statement.executeQuery()) {
                    return rows.next() ? rows.getInt(1) : null;
                }
            }
        });
    }

    boolean belongsToDestruction(int mapId) throws SQLException {
        try (var query = db.connection.prepareStatement("""
                SELECT 1 FROM written_maps w JOIN destructions d ON w.application_id=d.application_id WHERE w.map_id=?
                """)) {
            query.setInt(1, mapId);
            try (var rows = query.executeQuery()) { return rows.next(); }
        }
    }

    public CompletableFuture<List<Integer>> inArea(Application app) {
        return db.execute(() -> {
            var bounds = app.bounds();
            try (var statement = db.connection.prepareStatement("""
                    WITH candidates(map_id) AS (
                      SELECT map_id FROM written_maps WHERE world=? AND center_x BETWEEN ? AND ? AND center_z BETWEEN ? AND ?
                      UNION SELECT map_id FROM map_deliveries WHERE application_id=?
                      UNION
                      SELECT a.map_id FROM map_archive a JOIN map_originals o ON a.map_id=o.map_id
                      WHERE a.world=? AND a.source='protect'
                        AND a.min_x+(a.max_x-a.min_x+1)/2 BETWEEN ? AND ?
                        AND a.min_z+(a.max_z-a.min_z+1)/2 BETWEEN ? AND ?
                        AND NOT EXISTS (SELECT 1 FROM written_maps w WHERE w.map_id=a.map_id)
                    )
                    SELECT map_id FROM candidates
                    UNION
                    SELECT copy_map_id FROM map_copies WHERE source_map_id IN (SELECT map_id FROM candidates)
                    ORDER BY map_id
                    """)) {
                for (int start : new int[]{1, 7}) {
                    statement.setString(start, app.world());
                    statement.setInt(start + 1, bounds.minX());
                    statement.setInt(start + 2, bounds.maxX());
                    statement.setInt(start + 3, bounds.minZ());
                    statement.setInt(start + 4, bounds.maxZ());
                }
                statement.setLong(6, app.id());
                return readIds(statement);
            }
        });
    }

    private List<Integer> readIds(java.sql.PreparedStatement statement) throws SQLException {
        try (var rows = statement.executeQuery()) {
            var ids = new ArrayList<Integer>();
            while (rows.next()) ids.add(rows.getInt(1));
            return List.copyOf(ids);
        }
    }

    public CompletableFuture<List<Integer>> activeMapIds() {
        return db.execute(() -> {
            try (var statement = db.connection.prepareStatement("""
                    SELECT map_id FROM (
                      SELECT map_id FROM written_maps UNION SELECT map_id FROM map_originals
                      UNION SELECT copy_map_id AS map_id FROM map_copies
                    ) WHERE map_id NOT IN (SELECT map_id FROM blanked_maps)
                    """)) {
                return readIds(statement);
            }
        });
    }

    public CompletableFuture<Image> latest(int mapId) {
        return db.execute(() -> {
            try (var statement = db.connection.prepareStatement("""
                    SELECT m.pixels,m.metadata FROM archive_maps m WHERE map_id=? ORDER BY archive_id DESC LIMIT 1
                    """)) {
                statement.setInt(1, mapId);
                try (var rows = statement.executeQuery()) {
                    if (rows.next()) return new Image(JSON.fromJson(rows.getString(2), MapIdentity.class), rows.getBytes(1));
                }
            }
            try (var statement = db.connection.prepareStatement("""
                    SELECT * FROM map_archive WHERE map_id=? AND pixels IS NOT NULL ORDER BY id DESC LIMIT 1
                    """)) {
                statement.setInt(1, mapId);
                try (var rows = statement.executeQuery()) {
                    return rows.next() ? legacyImage(rows) : null;
                }
            }
        });
    }

    private Image legacyImage(ResultSet row) throws SQLException {
        int id = row.getInt("map_id");
        int size = row.getInt("max_x") - row.getInt("min_x") + 1;
        int scale = Math.clamp(Integer.numberOfTrailingZeros(Math.max(1, size / 128)), 0, 4);
        Database.Original original = db.original(id);
        var written = new Written(id, row.getString("world"), row.getInt("min_x") + size / 2,
                row.getInt("min_z") + size / 2, original == null ? null : original.owner(), null);
        return new Image(new MapIdentity(written, scale, true, original, null), row.getBytes("pixels"));
    }

    public CompletableFuture<Long> archive(Integer mapId, Area area, String source, String metadata, byte[] blocks, List<Image> maps) {
        return db.execute(() -> db.transaction(() -> insertArchive(mapId, area, source, metadata, blocks, maps)));
    }

    private long insertArchive(Integer mapId, Area area, String source, String metadata, byte[] blocks, List<Image> maps) throws SQLException {
        long id;
        try (var statement = db.connection.prepareStatement("""
                INSERT INTO map_archive(archive_key,map_id,world,min_x,min_y,min_z,max_x,max_y,max_z,pixels,blocks,meta,source,created_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id
                """)) {
            var bounds = area.bounds();
            statement.setString(1, mapId == null ? "area:" + area.world() + ":" + bounds.minX() + ":" + bounds.minZ() : "map:" + mapId);
            statement.setObject(2, mapId);
            statement.setString(3, area.world());
            statement.setInt(4, bounds.minX());
            statement.setInt(5, area.minY());
            statement.setInt(6, bounds.minZ());
            statement.setInt(7, bounds.maxX());
            statement.setInt(8, area.maxY());
            statement.setInt(9, bounds.maxZ());
            statement.setBytes(10, mapId == null || maps.isEmpty() ? null : maps.getFirst().pixels());
            statement.setBytes(11, blocks);
            statement.setString(12, metadata);
            statement.setString(13, source);
            statement.setLong(14, System.currentTimeMillis());
            try (var row = statement.executeQuery()) {
                if (!row.next()) throw new SQLException("Could not allocate archive ID");
                id = row.getLong(1);
            }
        }
        try (var statement = db.connection.prepareStatement("INSERT INTO archive_maps VALUES (?,?,?,?)")) {
            for (Image image : maps) {
                statement.setLong(1, id);
                statement.setInt(2, image.identity().written().id());
                statement.setBytes(3, image.pixels());
                statement.setString(4, JSON.toJson(image.identity()));
                statement.addBatch();
            }
            statement.executeBatch();
        }
        return id;
    }

    public CompletableFuture<List<ArchiveInfo>> list(Integer mapId) {
        return db.execute(() -> {
            try (var statement = db.connection.prepareStatement("""
                    SELECT a.id,a.map_id,a.world,a.min_x,a.min_y,a.min_z,a.max_x,a.max_y,a.max_z,a.meta,
                      a.source,a.created_at,a.blocks IS NOT NULL AS structure,
                      (SELECT count(*) FROM archive_maps m WHERE m.archive_id=a.id) AS images
                    FROM map_archive a WHERE ? IS NULL OR a.map_id=? OR EXISTS
                      (SELECT 1 FROM archive_maps m WHERE m.archive_id=a.id AND m.map_id=?)
                    ORDER BY a.id DESC LIMIT 100
                    """)) {
                for (int position = 1; position <= 3; position++) statement.setObject(position, mapId);
                try (var rows = statement.executeQuery()) {
                    var found = new ArrayList<ArchiveInfo>();
                    while (rows.next()) found.add(info(rows));
                    return List.copyOf(found);
                }
            }
        });
    }

    private ArchiveInfo info(ResultSet row) throws SQLException {
        int id = row.getInt("map_id");
        Integer mapId = row.wasNull() ? null : id;
        var bounds = new Bounds(row.getInt("min_x"), row.getInt("min_z"), row.getInt("max_x"), row.getInt("max_z"));
        var area = new Area(row.getString("world"), bounds, row.getInt("min_y"), row.getInt("max_y"));
        return new ArchiveInfo(row.getLong("id"), mapId, area, row.getString("meta"), row.getString("source"),
                row.getLong("created_at"), row.getBoolean("structure"), row.getInt("images"));
    }

    public CompletableFuture<Snapshot> snapshot(long id) {
        return db.execute(() -> {
            try (var statement = db.connection.prepareStatement("""
                    SELECT a.*, a.blocks IS NOT NULL AS structure,
                      (SELECT count(*) FROM archive_maps m WHERE m.archive_id=a.id) AS images
                    FROM map_archive a WHERE id=?
                    """)) {
                statement.setLong(1, id);
                try (var row = statement.executeQuery()) {
                    if (!row.next()) return null;
                    var archive = info(row);
                    var maps = readImages(id);
                    if (maps.isEmpty() && archive.mapId() != null && row.getBytes("pixels") != null) maps = List.of(legacyImage(row));
                    return new Snapshot(archive, row.getBytes("blocks"), maps);
                }
            }
        });
    }

    private List<Image> readImages(long id) throws SQLException {
        try (var statement = db.connection.prepareStatement("SELECT pixels,metadata FROM archive_maps WHERE archive_id=? ORDER BY map_id")) {
            statement.setLong(1, id);
            try (var rows = statement.executeQuery()) {
                var images = new ArrayList<Image>();
                while (rows.next()) images.add(new Image(JSON.fromJson(rows.getString(2), MapIdentity.class), rows.getBytes(1)));
                return List.copyOf(images);
            }
        }
    }

    public CompletableFuture<Destruction> reserveDestroy(long id) {
        return db.execute(() -> {
            var app = db.application(id);
            if (app == null || !app.protects()) return null;
            for (var other : db.applications()) {
                if (other.id() != id && other.protects() && app.world().equals(other.world())
                        && app.bounds().intersects(other.bounds())) return null;
            }
            try (var statement = db.connection.prepareStatement("INSERT OR IGNORE INTO destructions(application_id) VALUES (?)")) {
                statement.setLong(1, id);
                statement.executeUpdate();
            }
            db.loadCaches();
            try (var statement = db.connection.prepareStatement("SELECT archive_id FROM destructions WHERE application_id=?")) {
                statement.setLong(1, id);
                try (var row = statement.executeQuery()) {
                    return row.next() ? new Destruction(id, longOrNull(row, "archive_id")) : null;
                }
            }
        });
    }

    public CompletableFuture<Long> saveBeforeDestroy(Application app, Area area, byte[] blocks, List<Image> images) {
        return db.execute(() -> db.transaction(() -> {
            long archive = insertArchive(null, area, "before_destroy", JSON.toJson(app), blocks, images);
            try (var statement = db.connection.prepareStatement("UPDATE destructions SET archive_id=? WHERE application_id=?")) {
                statement.setLong(1, archive);
                statement.setLong(2, app.id());
                if (statement.executeUpdate() != 1) throw new SQLException("Missing destruction journal");
            }
            return archive;
        }));
    }

    public CompletableFuture<Void> finishDestroy(Application app, List<Integer> ids) {
        return db.execute(() -> {
            db.transaction(() -> {
                for (int id : ids) {
                    updateId("INSERT OR IGNORE INTO blanked_maps VALUES (?)", id);
                    updateId("DELETE FROM map_deliveries WHERE map_id=?", id);
                    updateId("DELETE FROM map_copies WHERE copy_map_id=?", id);
                }
                for (int id : ids) {
                    updateId("DELETE FROM map_originals WHERE map_id=?", id);
                    updateId("DELETE FROM written_maps WHERE map_id=?", id);
                }
                updateId("DELETE FROM regions WHERE application_id=?", app.id());
                updateId("DELETE FROM generations WHERE application_id=?", app.id());
                updateId("UPDATE applications SET status='destroyed' WHERE id=?", app.id());
                updateId("DELETE FROM destructions WHERE application_id=?", app.id());
                try (var statement = db.connection.prepareStatement("INSERT INTO pending_notifications (player_uuid,message,created_at) VALUES (?,?,?)")) {
                    statement.setString(1, app.owner().toString());
                    statement.setString(2, "你的地图画（申请 #" + app.id() + "）已被销毁");
                    statement.setLong(3, System.currentTimeMillis());
                    statement.executeUpdate();
                }
                return null;
            });
            db.loadCaches();
            return null;
        });
    }

    public CompletableFuture<List<Long>> pendingGenerations() {
        return db.execute(() -> {
            try (var statement = db.connection.createStatement();
                 var rows = statement.executeQuery("SELECT application_id FROM generations ORDER BY application_id")) {
                var ids = new ArrayList<Long>();
                while (rows.next()) ids.add(rows.getLong(1));
                return List.copyOf(ids);
            }
        });
    }

    public CompletableFuture<Void> finishGeneration(long id) {
        return db.execute(() -> {
            updateId("DELETE FROM generations WHERE application_id=?", id);
            return null;
        });
    }

    public CompletableFuture<Void> registerRestored(List<Image> images) {
        return db.execute(() -> {
            db.transaction(() -> {
                for (var image : images) restoreIdentity(image.identity());
                for (var image : images) {
                    var identity = image.identity();
                    if (identity.source() == null) continue;
                    try (var statement = db.connection.prepareStatement("""
                            INSERT OR IGNORE INTO map_copies (copy_map_id,source_map_id)
                            SELECT ?,map_id FROM map_originals WHERE map_id=?
                            """)) {
                        statement.setInt(1, identity.written().id());
                        statement.setInt(2, identity.source());
                        statement.executeUpdate();
                    }
                }
                return null;
            });
            db.loadCaches();
            return null;
        });
    }

    private void restoreIdentity(MapIdentity identity) throws SQLException {
        var map = identity.written();
        updateId("DELETE FROM blanked_maps WHERE map_id=?", map.id());
        if (identity.source() == null) writeMap(map);
        if (identity.original() != null) insertOriginal(identity.original());
    }

    private void insertOriginal(Database.Original original) throws SQLException {
        try (var statement = db.connection.prepareStatement("INSERT OR IGNORE INTO map_originals VALUES (?,?,?,?,?)")) {
            statement.setInt(1, original.id());
            statement.setString(2, original.owner().toString());
            statement.setString(3, original.author());
            statement.setLong(4, original.createdAt());
            statement.setString(5, original.displayName());
            statement.executeUpdate();
        }
    }

    public CompletableFuture<java.util.Set<Integer>> generatedTiles(long application) {
        return db.execute(() -> {
            try (var statement = db.connection.prepareStatement("SELECT tile FROM map_deliveries WHERE application_id=?")) {
                statement.setLong(1, application);
                return java.util.Set.copyOf(readIds(statement));
            }
        });
    }

    public CompletableFuture<Boolean> generate(Application app, int tile, Area area, Image image) {
        return db.execute(() -> {
            var current = db.application(app.id());
            if (current == null || !current.status().equals("approved") || db.destroying(app.id())) return false;
            db.transaction(() -> {
                var identity = image.identity();
                insertOriginal(Objects.requireNonNull(identity.original()));
                writeMap(identity.written());
                insertArchive(identity.written().id(), area, "approve", JSON.toJson(app), null, List.of(image));
                writeJob(ArchiveJob.tile(identity.written().id(), area, app));
                try (var statement = db.connection.prepareStatement("INSERT INTO map_deliveries(application_id,tile,map_id,player_uuid) VALUES (?,?,?,?)")) {
                    statement.setLong(1, app.id());
                    statement.setInt(2, tile);
                    statement.setInt(3, identity.written().id());
                    statement.setString(4, app.owner().toString());
                    statement.executeUpdate();
                }
                return null;
            });
            db.loadCaches();
            return true;
        });
    }

    public CompletableFuture<List<Delivery>> deliveries(UUID player) {
        return db.execute(() -> {
            try (var statement = db.connection.prepareStatement("""
                    SELECT application_id,map_id FROM map_deliveries WHERE player_uuid=? AND delivered_at IS NULL ORDER BY application_id,tile
                    """)) {
                statement.setString(1, player.toString());
                try (var rows = statement.executeQuery()) {
                    var deliveries = new ArrayList<Delivery>();
                    while (rows.next()) {
                        var original = db.original(rows.getInt("map_id"));
                        if (original != null) deliveries.add(new Delivery(rows.getLong(1), original.id(), original));
                    }
                    return List.copyOf(deliveries);
                }
            }
        });
    }

    public CompletableFuture<Void> markDelivered(List<Delivery> deliveries) {
        return db.execute(() -> {
            try (var statement = db.connection.prepareStatement("UPDATE map_deliveries SET delivered_at=? WHERE map_id=?")) {
                for (var delivery : deliveries) {
                    statement.setLong(1, System.currentTimeMillis());
                    statement.setInt(2, delivery.mapId());
                    statement.addBatch();
                }
                statement.executeBatch();
            }
            return null;
        });
    }

    private void updateId(String sql, long id) throws SQLException {
        try (var statement = db.connection.prepareStatement(sql)) {
            statement.setLong(1, id);
            statement.executeUpdate();
        }
    }

    private Long longOrNull(ResultSet row, String field) throws SQLException {
        long value = row.getLong(field);
        return row.wasNull() ? null : value;
    }
}
