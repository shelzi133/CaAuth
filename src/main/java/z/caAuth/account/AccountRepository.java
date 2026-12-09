package z.caAuth.account;

import z.caAuth.config.MainConfig;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.security.SecureRandom;
import java.sql.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

public class AccountRepository {
    private final File dbFile;
    private final MainConfig.Database database;
    private final boolean mysql;
    private static final String LINKED_BANS = "linked_bans";
    private static final List<String> TABLES = List.of("accounts", "activerole", "twink_invites", "skin_profiles", LINKED_BANS);
    private final Logger logger;
    private final SecureRandom random = new SecureRandom();
    private Connection connection;

    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement statement) throws SQLException;
    }

    @FunctionalInterface
    private interface RowMapper<T> {
        T map(ResultSet rs) throws SQLException;
    }

    public AccountRepository(File dataFolder, Logger logger, MainConfig.Database database) {
        this(new File(dataFolder, "db/accounts.db"), logger, database, database.mysql);
    }

    private AccountRepository(File file, Logger logger, MainConfig.Database database, boolean mysql) {
        this.database = database;
        this.mysql = mysql;
        this.dbFile = file;
        this.logger = logger;
        initializeDatabase();
    }

    private void initializeDatabase() {
        try {
            dbFile.getParentFile().mkdirs();
            createTables();
        } catch (SQLException e) {
            close();
            throw new IllegalStateException("Ошибка при инициализации базы данных", e);
        }
    }

    private synchronized void createTables() throws SQLException {
        try (Statement stmt = getConnection().createStatement()) {
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS linked_bans (
                        ban_id INTEGER NOT NULL, issued_at BIGINT NOT NULL, player_uuid VARCHAR(36) NOT NULL,
                        source_id INTEGER NOT NULL, source_uuid VARCHAR(36) NOT NULL, source_name VARCHAR(191) NOT NULL,
                        moderator_name VARCHAR(191), expires_at BIGINT NOT NULL, PRIMARY KEY (ban_id, issued_at)
                    )
                    """);
        }
        if (mysql) {
            try (Statement stmt = getConnection().createStatement()) {
                for (String definition : List.of(
                    "accounts (player_uuid VARCHAR(36) PRIMARY KEY, bound INT DEFAULT 0, binding_type VARCHAR(32), binding_id VARCHAR(191), pending_code VARCHAR(64), last_confirmed_at BIGINT DEFAULT 0, created_at BIGINT DEFAULT (UNIX_TIMESTAMP()), updated_at BIGINT DEFAULT (UNIX_TIMESTAMP()), last_confirmed_ip VARCHAR(64), player_name VARCHAR(191), pending_code_created_at BIGINT DEFAULT 0, owner_uuid VARCHAR(36), INDEX(binding_id), INDEX(owner_uuid))",
                    "activerole (player_uuid VARCHAR(36) PRIMARY KEY, overridden INT DEFAULT 0)",
                    "twink_invites (twink_name VARCHAR(191) PRIMARY KEY, real_name VARCHAR(191) NOT NULL, owner_uuid VARCHAR(36) NOT NULL, code VARCHAR(64) NOT NULL, created_at BIGINT NOT NULL)",
                    "skin_profiles (player_uuid VARCHAR(36) NOT NULL, slot INT NOT NULL, source TEXT NOT NULL, input TEXT NOT NULL, skin_id TEXT NOT NULL, skin_type TEXT NOT NULL, variant TEXT NOT NULL, texture_value MEDIUMTEXT NOT NULL, texture_signature TEXT, updated_at BIGINT DEFAULT (UNIX_TIMESTAMP()), PRIMARY KEY(player_uuid,slot))")) {
                    stmt.execute("CREATE TABLE IF NOT EXISTS " + definition + " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
                }
            }
            return;
        }
        String createTableSQL = """
            CREATE TABLE IF NOT EXISTS accounts (
                player_uuid TEXT PRIMARY KEY,
                bound INTEGER DEFAULT 0,
                binding_type TEXT,
                binding_id TEXT,
                pending_code TEXT,
                last_confirmed_at INTEGER DEFAULT 0,
                created_at INTEGER DEFAULT (strftime('%s', 'now')),
                updated_at INTEGER DEFAULT (strftime('%s', 'now'))
            )
        """;

        String createTable2SQL = """
            CREATE TABLE IF NOT EXISTS activerole (
                player_uuid TEXT PRIMARY KEY,
                overridden INTEGER DEFAULT 0
            )
        """;

        String createTable3SQL = """
            CREATE TABLE IF NOT EXISTS twink_invites (
                twink_name TEXT PRIMARY KEY,
                real_name TEXT NOT NULL,
                owner_uuid TEXT NOT NULL,
                code TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
        """;

        String createTable4SQL = """
            CREATE TABLE IF NOT EXISTS skin_profiles (
                player_uuid TEXT NOT NULL,
                slot INTEGER NOT NULL,
                source TEXT NOT NULL,
                input TEXT NOT NULL,
                skin_id TEXT NOT NULL,
                skin_type TEXT NOT NULL,
                variant TEXT NOT NULL,
                texture_value TEXT NOT NULL,
                texture_signature TEXT,
                updated_at INTEGER DEFAULT (strftime('%s', 'now')),
                PRIMARY KEY (player_uuid, slot)
            )
        """;

        try (Statement stmt = getConnection().createStatement()) {
            stmt.execute(createTableSQL);
            stmt.execute(createTable2SQL);
            stmt.execute(createTable3SQL);
            stmt.execute(createTable4SQL);
        }

        addColumnIfMissing("last_confirmed_at INTEGER DEFAULT 0");
        addColumnIfMissing("last_confirmed_ip TEXT");
        addColumnIfMissing("player_name TEXT");
        addColumnIfMissing("pending_code_created_at INTEGER DEFAULT 0");
        addColumnIfMissing("owner_uuid TEXT");

        try (Statement stmt = getConnection().createStatement()) {
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_binding_id ON accounts(binding_id)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_binding_type ON accounts(binding_type)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_owner_uuid ON accounts(owner_uuid)");
            try {
                stmt.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_accounts_main_binding ON accounts(binding_type, binding_id) WHERE bound = 1 AND owner_uuid IS NULL");
            } catch (SQLException e) {
                logger.warning("Не удалось создать уникальный индекс привязок (возможно, в базе уже есть дубликаты): " + e.getMessage());
            }
        }
    }

    private void addColumnIfMissing(String columnDefinition) {
        try (Statement stmt = getConnection().createStatement()) {
            stmt.execute("ALTER TABLE accounts ADD COLUMN " + columnDefinition);
        } catch (SQLException ignored) {
        }
    }

    public static final class DatabaseUnavailableException extends RuntimeException {
        public DatabaseUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private Connection getConnection() throws SQLException {
        if (connection != null) {
            boolean valid;
            try {
                valid = !connection.isClosed() && (!mysql || connection.isValid(2));
            } catch (SQLException e) {
                valid = false;
            }
            if (!valid) {
                try {
                    connection.close();
                } catch (SQLException ignored) {
                }
                connection = null;
            }
        }
        if (connection == null) {
            if (mysql) {
                if (!database.url.startsWith("jdbc:mysql://")) throw new SQLException("Ожидается URL jdbc:mysql://");
                try {
                    Class.forName("com.mysql.cj.jdbc.Driver");
                } catch (ClassNotFoundException e) {
                    throw new SQLException("Драйвер MySQL недоступен", e);
                }
                connection = DriverManager.getConnection(database.url, database.username, database.password);
            } else {
                connection = DriverManager.getConnection("jdbc:sqlite:" + dbFile.getAbsolutePath());
            }
        }
        return connection;
    }

    private void resetConnectionQuietly() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ignored) {
            }
            connection = null;
        }
    }

    private String dialect(String sql) {
        if (!mysql) return sql;
        return sql.replace("strftime('%s', 'now')", "UNIX_TIMESTAMP()")
                .replace(" COLLATE NOCASE", "")
                .replace("INSERT OR REPLACE", "REPLACE")
                .replaceAll("ON CONFLICT\\([^)]+\\) DO UPDATE SET", "ON DUPLICATE KEY UPDATE")
                .replaceAll("excluded\\.([a-z_]+)", "VALUES($1)");
    }

    private synchronized <T> T queryOneStrict(String sql, Binder binder, RowMapper<T> mapper, T fallback, String error) {
        SQLException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try (PreparedStatement pstmt = getConnection().prepareStatement(dialect(sql))) {
                binder.bind(pstmt);
                try (ResultSet rs = pstmt.executeQuery()) {
                    return rs.next() ? mapper.map(rs) : fallback;
                }
            } catch (SQLException e) {
                last = e;
                resetConnectionQuietly();
            }
        }
        logger.log(Level.WARNING, error, last);
        throw new DatabaseUnavailableException(error, last);
    }

    private synchronized <T> T queryOne(String sql, Binder binder, RowMapper<T> mapper, T fallback, String error) {
        try {
            return queryOneStrict(sql, binder, mapper, fallback, error);
        } catch (DatabaseUnavailableException e) {
            return fallback;
        }
    }

    private synchronized <T> List<T> queryList(String sql, Binder binder, RowMapper<T> mapper, String error) {
        SQLException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            List<T> result = new ArrayList<>();
            try (PreparedStatement pstmt = getConnection().prepareStatement(dialect(sql))) {
                binder.bind(pstmt);
                try (ResultSet rs = pstmt.executeQuery()) {
                    while (rs.next()) {
                        result.add(mapper.map(rs));
                    }
                }
                return result;
            } catch (SQLException e) {
                last = e;
                resetConnectionQuietly();
            }
        }
        logger.log(Level.WARNING, error, last);
        return new ArrayList<>();
    }

    private synchronized boolean update(String sql, Binder binder, String error) {
        SQLException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try (PreparedStatement pstmt = getConnection().prepareStatement(dialect(sql))) {
                binder.bind(pstmt);
                pstmt.executeUpdate();
                return true;
            } catch (SQLException e) {
                last = e;
                resetConnectionQuietly();
            }
        }
        logger.log(Level.WARNING, error, last);
        return false;
    }

    private static Binder uuid(UUID playerUUID) {
        return pstmt -> pstmt.setString(1, playerUUID.toString());
    }

    private static UUID readUuid(ResultSet rs) throws SQLException {
        return UUID.fromString(rs.getString("player_uuid"));
    }

    public boolean isBound(UUID playerUUID) {
        return queryOne("SELECT bound FROM accounts WHERE player_uuid = ?",
                uuid(playerUUID), rs -> rs.getInt("bound") == 1, false,
                "Ошибка при проверке привязки");
    }

    public boolean isBoundStrict(UUID playerUUID) {
        return queryOneStrict("SELECT bound FROM accounts WHERE player_uuid = ?",
                uuid(playerUUID), rs -> rs.getInt("bound") == 1, false,
                "Ошибка при проверке привязки");
    }

    public boolean isActiveRole(UUID playerUUID) {
        return getOverriddenState(playerUUID) == 1;
    }

    public int getOverriddenState(UUID playerUUID) {
        return queryOne("SELECT overridden FROM activerole WHERE player_uuid = ?",
                uuid(playerUUID), rs -> rs.getInt("overridden"), 0,
                "Ошибка при проверке overridden активной роли");
    }

    public void setOverridden(UUID playerUUID, boolean overridden) {
        setOverriddenState(playerUUID, overridden ? 1 : 0);
    }

    public void setOverriddenState(UUID playerUUID, int state) {
        update("INSERT OR REPLACE INTO activerole (player_uuid, overridden) VALUES (?, ?)", pstmt -> {
            pstmt.setString(1, playerUUID.toString());
            pstmt.setInt(2, state);
        }, "Ошибка при записи overridden активной роли");
    }

    public synchronized Map<UUID, String> getBindingsByType(String type) {
        String sql = "SELECT player_uuid, binding_id FROM accounts WHERE bound = 1 AND owner_uuid IS NULL AND binding_type = ? AND binding_id IS NOT NULL";
        Map<UUID, String> result = new LinkedHashMap<>();
        try (PreparedStatement pstmt = getConnection().prepareStatement(dialect(sql))) {
            pstmt.setString(1, type);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    result.put(readUuid(rs), rs.getString("binding_id"));
                }
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, "Ошибка при получении привязок по типу", e);
        }
        return result;
    }

    public synchronized List<String> getRegisteredPlayerNames() {
        String sql = "SELECT player_name FROM accounts WHERE bound = 1 AND player_name IS NOT NULL AND player_name != '' ORDER BY player_name COLLATE NOCASE";
        List<String> result = new ArrayList<>();
        try (PreparedStatement pstmt = getConnection().prepareStatement(dialect(sql));
             ResultSet rs = pstmt.executeQuery()) {
            while (rs.next()) {
                result.add(rs.getString("player_name"));
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, "Ошибка при получении ников зарегистрированных игроков", e);
        }
        return result;
    }

    public void bind(UUID playerUUID, String bindingType, String bindingId) {
        String sql = """
            INSERT INTO accounts (player_uuid, bound, binding_type, binding_id, updated_at)
            VALUES (?, 1, ?, ?, strftime('%s', 'now'))
            ON CONFLICT(player_uuid) DO UPDATE SET
                bound = 1,
                binding_type = excluded.binding_type,
                binding_id = excluded.binding_id,
                owner_uuid = NULL,
                pending_code = NULL,
                updated_at = excluded.updated_at
        """;
        update(sql, pstmt -> {
            pstmt.setString(1, playerUUID.toString());
            pstmt.setString(2, bindingType);
            pstmt.setString(3, bindingId);
        }, "Ошибка при привязке " + bindingType);
    }

    public String getBindingType(UUID playerUUID) {
        return queryOne("SELECT binding_type FROM accounts WHERE player_uuid = ?",
                uuid(playerUUID), rs -> rs.getString("binding_type"), null,
                "Ошибка при получении типа привязки");
    }

    public String getBindingId(UUID playerUUID) {
        return queryOne("SELECT binding_id FROM accounts WHERE player_uuid = ?",
                uuid(playerUUID), rs -> rs.getString("binding_id"), null,
                "Ошибка при получении ID привязки");
    }

    public String getBindingId(UUID playerUUID, String bindingType) {
        return queryOne("SELECT binding_id FROM accounts WHERE player_uuid = ? AND binding_type = ? COLLATE NOCASE",
                pstmt -> {
                    pstmt.setString(1, playerUUID.toString());
                    pstmt.setString(2, bindingType);
                }, rs -> rs.getString("binding_id"), null,
                "Ошибка при получении ID привязки " + bindingType);
    }

    public UUID getPlayerByBinding(String bindingType, String bindingId) {
        return queryOne("SELECT player_uuid FROM accounts WHERE owner_uuid IS NULL AND binding_type = ? AND binding_id = ?", pstmt -> {
            pstmt.setString(1, bindingType);
            pstmt.setString(2, bindingId);
        }, AccountRepository::readUuid, null, "Ошибка при поиске игрока по ID " + bindingType);
    }

    public void unbind(UUID playerUUID) {
        update("DELETE FROM accounts WHERE player_uuid = ?", uuid(playerUUID),
                "Ошибка при отвязке аккаунта");
    }

    public synchronized String generateVerificationCode(UUID playerUUID, String playerName, long notBeforeEpochSeconds) {
        String code;
        do {
            code = String.format("%06d", random.nextInt(1_000_000));
        } while (findActiveCodeOwner(code, notBeforeEpochSeconds) != null);

        String finalCode = code;
        String sql = """
            INSERT INTO accounts (player_uuid, pending_code, pending_code_created_at, player_name, updated_at)
            VALUES (?, ?, strftime('%s', 'now'), ?, strftime('%s', 'now'))
            ON CONFLICT(player_uuid) DO UPDATE SET
                pending_code = excluded.pending_code,
                pending_code_created_at = excluded.pending_code_created_at,
                player_name = COALESCE(excluded.player_name, accounts.player_name),
                updated_at = excluded.updated_at
        """;
        boolean saved = update(sql, pstmt -> {
            pstmt.setString(1, playerUUID.toString());
            pstmt.setString(2, finalCode);
            pstmt.setString(3, playerName);
        }, "Ошибка при генерации кода верификации");
        return saved ? code : null;
    }

    public synchronized boolean bindIfFree(UUID playerUUID, String bindingType, String bindingId) {
        UUID existing = queryOneStrict(
                "SELECT player_uuid FROM accounts WHERE binding_type = ? AND binding_id = ? AND bound = 1 AND owner_uuid IS NULL LIMIT 1",
                pstmt -> {
                    pstmt.setString(1, bindingType);
                    pstmt.setString(2, bindingId);
                }, AccountRepository::readUuid, null, "Ошибка при проверке привязки по ID " + bindingType);
        if (existing != null && !existing.equals(playerUUID)) {
            return false;
        }
        String sql = """
            INSERT INTO accounts (player_uuid, bound, binding_type, binding_id, pending_code, owner_uuid, updated_at)
            VALUES (?, 1, ?, ?, NULL, NULL, strftime('%s', 'now'))
            ON CONFLICT(player_uuid) DO UPDATE SET
                bound = 1,
                binding_type = excluded.binding_type,
                binding_id = excluded.binding_id,
                pending_code = NULL,
                owner_uuid = NULL,
                updated_at = excluded.updated_at
        """;
        return update(sql, pstmt -> {
            pstmt.setString(1, playerUUID.toString());
            pstmt.setString(2, bindingType);
            pstmt.setString(3, bindingId);
        }, "Ошибка при привязке аккаунта");
    }

    public synchronized boolean bindTwinkIfValid(UUID twinkUUID, UUID ownerUUID, String twinkName) {
        if (isBoundStrict(twinkUUID)) {
            return false;
        }
        if (!isBoundStrict(ownerUUID) || getOwner(ownerUUID) != null) {
            return false;
        }
        String bindingType = getBindingType(ownerUUID);
        String bindingId = getBindingId(ownerUUID);
        if (bindingType == null || bindingId == null) {
            return false;
        }
        bindTwink(twinkUUID, ownerUUID, bindingType, bindingId, twinkName);
        deleteInvite(twinkName.toLowerCase(java.util.Locale.ROOT));
        return true;
    }

    public synchronized List<TwinkRow> unbindWithTwinks(UUID playerUUID) {
        List<TwinkRow> twinks = getOwner(playerUUID) != null ? List.of() : getTwinks(playerUUID);
        unbind(playerUUID);
        deleteTwinks(playerUUID);
        deleteInvites(playerUUID);
        return twinks;
    }

    public void updatePlayerNameIfPresent(UUID playerUUID, String playerName) {
        if (playerName == null || playerName.isBlank()) {
            return;
        }
        update("UPDATE accounts SET player_name = ?, updated_at = strftime('%s', 'now') WHERE player_uuid = ? AND (player_name IS NULL OR player_name <> ?)",
                pstmt -> {
                    pstmt.setString(1, playerName);
                    pstmt.setString(2, playerUUID.toString());
                    pstmt.setString(3, playerName);
                }, "Ошибка при обновлении ника игрока");
    }

    public synchronized UUID consumePendingCode(String code, long notBeforeEpochSeconds) {
        UUID owner = findActiveCodeOwner(code, notBeforeEpochSeconds);
        if (owner != null) {
            update("UPDATE accounts SET pending_code = NULL, updated_at = strftime('%s', 'now') WHERE player_uuid = ?",
                    uuid(owner), "Ошибка при погашении кода верификации");
        }
        return owner;
    }

    private UUID findActiveCodeOwner(String code, long notBeforeEpochSeconds) {
        return queryOne("SELECT player_uuid FROM accounts WHERE pending_code = ? AND pending_code_created_at >= ? LIMIT 1",
                pstmt -> {
                    pstmt.setString(1, code);
                    pstmt.setLong(2, notBeforeEpochSeconds);
                }, AccountRepository::readUuid, null, "Ошибка при поиске игрока по коду верификации");
    }

    public void setPlayerName(UUID playerUUID, String playerName) {
        String sql = """
            INSERT INTO accounts (player_uuid, player_name, updated_at)
            VALUES (?, ?, strftime('%s', 'now'))
            ON CONFLICT(player_uuid) DO UPDATE SET
                player_name = excluded.player_name,
                updated_at = excluded.updated_at
        """;
        update(sql, pstmt -> {
            pstmt.setString(1, playerUUID.toString());
            pstmt.setString(2, playerName);
        }, "Ошибка при сохранении ника игрока");
    }

    public String getPlayerName(UUID playerUUID) {
        return queryOne("SELECT player_name FROM accounts WHERE player_uuid = ?",
                uuid(playerUUID), rs -> rs.getString("player_name"), null,
                "Ошибка при получении ника игрока");
    }

    public long getLastConfirmedAt(UUID playerUUID) {
        return queryOne("SELECT last_confirmed_at FROM accounts WHERE player_uuid = ?",
                uuid(playerUUID), rs -> rs.getLong("last_confirmed_at"), 0L,
                "Ошибка при получении времени подтверждения входа");
    }

    public void setLastConfirmedAt(UUID playerUUID, long epochSeconds) {
        update("UPDATE accounts SET last_confirmed_at = ?, updated_at = strftime('%s', 'now') WHERE player_uuid = ?", pstmt -> {
            pstmt.setLong(1, epochSeconds);
            pstmt.setString(2, playerUUID.toString());
        }, "Ошибка при сохранении времени подтверждения входа");
    }

    public boolean hasOtherBoundAccountAtIp(UUID uuid, String ip) {
        if (ip == null || ip.isBlank()) return false;
        return queryOne("SELECT 1 FROM accounts WHERE bound = 1 AND last_confirmed_ip = ? AND player_uuid <> ? LIMIT 1",
                statement -> {
                    statement.setString(1, ip);
                    statement.setString(2, uuid.toString());
                }, row -> true, false, "Ошибка при поиске аккаунта по IP");
    }

    public String getLastConfirmedIp(UUID playerUUID) {
        return queryOne("SELECT last_confirmed_ip FROM accounts WHERE player_uuid = ?",
                uuid(playerUUID), rs -> rs.getString("last_confirmed_ip"), null,
                "Ошибка при получении IP подтверждения входа");
    }

    public void setLastConfirmedIp(UUID playerUUID, String ip) {
        update("UPDATE accounts SET last_confirmed_ip = ?, updated_at = strftime('%s', 'now') WHERE player_uuid = ?", pstmt -> {
            pstmt.setString(1, ip);
            pstmt.setString(2, playerUUID.toString());
        }, "Ошибка при сохранении IP подтверждения входа");
    }

    public record TwinkRow(UUID uuid, String name) {
    }

    public record Invite(String twinkName, String realName, UUID owner, String code, long createdAt) {
    }

    private static Invite readInvite(ResultSet rs) throws SQLException {
        return new Invite(rs.getString("twink_name"), rs.getString("real_name"), UUID.fromString(rs.getString("owner_uuid")),
                rs.getString("code"), rs.getLong("created_at"));
    }

    public void bindTwink(UUID twinkUUID, UUID ownerUUID, String bindingType, String bindingId, String twinkName) {
        String sql = """
            INSERT INTO accounts (player_uuid, bound, binding_type, binding_id, owner_uuid, player_name, updated_at)
            VALUES (?, 1, ?, ?, ?, ?, strftime('%s', 'now'))
            ON CONFLICT(player_uuid) DO UPDATE SET
                bound = 1,
                binding_type = excluded.binding_type,
                binding_id = excluded.binding_id,
                owner_uuid = excluded.owner_uuid,
                player_name = excluded.player_name,
                pending_code = NULL,
                updated_at = excluded.updated_at
        """;
        update(sql, pstmt -> {
            pstmt.setString(1, twinkUUID.toString());
            pstmt.setString(2, bindingType);
            pstmt.setString(3, bindingId);
            pstmt.setString(4, ownerUUID.toString());
            pstmt.setString(5, twinkName);
        }, "Ошибка при привязке твинка");
    }

    public UUID getBoundPlayerByName(String playerName) {
        return queryOne("SELECT player_uuid FROM accounts WHERE bound = 1 AND player_name = ? COLLATE NOCASE LIMIT 1",
                pstmt -> pstmt.setString(1, playerName), AccountRepository::readUuid, null,
                "Ошибка при поиске привязанного игрока по нику");
    }

    public UUID getOwner(UUID playerUUID) {
        return queryOne("SELECT owner_uuid FROM accounts WHERE player_uuid = ? AND owner_uuid IS NOT NULL",
                uuid(playerUUID), rs -> UUID.fromString(rs.getString("owner_uuid")), null,
                "Ошибка при получении владельца твинка");
    }

    public record LinkedBan(int id, long date, UUID player, int sourceId, UUID source, String name,
                            String moderator, long expires) {}

    public void saveLinkedBan(LinkedBan ban) {
        boolean saved = update("INSERT OR REPLACE INTO linked_bans (ban_id, issued_at, player_uuid, source_id, source_uuid, source_name, moderator_name, expires_at) VALUES (?,?,?,?,?,?,?,?)", stmt -> {
            stmt.setInt(1, ban.id());
            stmt.setLong(2, ban.date());
            stmt.setString(3, ban.player().toString());
            stmt.setInt(4, ban.sourceId());
            stmt.setString(5, ban.source().toString());
            stmt.setString(6, ban.name());
            stmt.setString(7, ban.moderator());
            stmt.setLong(8, ban.expires());
        }, "Ошибка при сохранении связи банов FlectonePulse");
        if (!saved) throw new IllegalStateException("Не удалось сохранить связь бана " + ban.id());
    }

    public LinkedBan linkedBan(int id, long date) {
        return queryOne("SELECT * FROM linked_bans WHERE ban_id=? AND issued_at=?", stmt -> {
            stmt.setInt(1, id);
            stmt.setLong(2, date);
        }, AccountRepository::readLinkedBan, null, "Ошибка при поиске связанного бана");
    }

    public List<LinkedBan> bansFrom(UUID source) {
        return queryList("SELECT * FROM linked_bans WHERE source_uuid=? AND ban_id<>source_id",
                uuid(source), AccountRepository::readLinkedBan, "Ошибка при поиске банов твинков");
    }

    public List<LinkedBan> bansRelatedTo(UUID playerOrSource) {
        return queryList(
                "SELECT * FROM linked_bans WHERE source_uuid=? OR source_id IN (SELECT source_id FROM linked_bans WHERE player_uuid=?)",
                stmt -> {
                    stmt.setString(1, playerOrSource.toString());
                    stmt.setString(2, playerOrSource.toString());
                }, AccountRepository::readLinkedBan, "Ошибка при поиске связанных банов");
    }

    public void deleteLinkedBansForPlayer(UUID playerUUID) {
        update("DELETE FROM linked_bans WHERE player_uuid=? OR source_uuid=?",
                stmt -> {
                    stmt.setString(1, playerUUID.toString());
                    stmt.setString(2, playerUUID.toString());
                }, "Ошибка при удалении связанных банов");
    }

    public void pruneExpiredBans() {
        update("DELETE FROM linked_bans WHERE expires_at<>-1 AND expires_at<=?",
                stmt -> stmt.setLong(1, System.currentTimeMillis()), "Ошибка при очистке истекших банов");
    }

    private static LinkedBan readLinkedBan(ResultSet rs) throws SQLException {
        return new LinkedBan(rs.getInt("ban_id"), rs.getLong("issued_at"), readUuid(rs), rs.getInt("source_id"),
                UUID.fromString(rs.getString("source_uuid")), rs.getString("source_name"),
                rs.getString("moderator_name"), rs.getLong("expires_at"));
    }

    public List<TwinkRow> getTwinks(UUID ownerUUID) {
        return queryList("SELECT player_uuid, player_name FROM accounts WHERE owner_uuid = ? AND bound = 1 ORDER BY updated_at",
                uuid(ownerUUID), rs -> new TwinkRow(readUuid(rs), rs.getString("player_name")),
                "Ошибка при получении твинков");
    }

    public void deleteTwinks(UUID ownerUUID) {
        update("DELETE FROM accounts WHERE owner_uuid = ?", uuid(ownerUUID), "Ошибка при удалении твинков");
    }

    public void createInvite(String twinkName, String realName, UUID ownerUUID, String code, long createdAt) {
        update("INSERT OR REPLACE INTO twink_invites (twink_name, real_name, owner_uuid, code, created_at) VALUES (?, ?, ?, ?, ?)", pstmt -> {
            pstmt.setString(1, twinkName);
            pstmt.setString(2, realName);
            pstmt.setString(3, ownerUUID.toString());
            pstmt.setString(4, code);
            pstmt.setLong(5, createdAt);
        }, "Ошибка при создании приглашения твинка");
    }

    public Invite findInvite(String twinkName, long notBeforeEpochSeconds) {
        return queryOne("SELECT twink_name, real_name, owner_uuid, code, created_at FROM twink_invites WHERE twink_name = ? AND created_at >= ?", pstmt -> {
            pstmt.setString(1, twinkName);
            pstmt.setLong(2, notBeforeEpochSeconds);
        }, AccountRepository::readInvite, null, "Ошибка при поиске приглашения твинка");
    }

    public List<Invite> getInvites(UUID ownerUUID, long notBeforeEpochSeconds) {
        return queryList("SELECT twink_name, real_name, owner_uuid, code, created_at FROM twink_invites WHERE owner_uuid = ? AND created_at >= ? ORDER BY created_at", pstmt -> {
            pstmt.setString(1, ownerUUID.toString());
            pstmt.setLong(2, notBeforeEpochSeconds);
        }, AccountRepository::readInvite, "Ошибка при получении приглашений твинков");
    }

    public boolean isInviteCodeTaken(String code, long notBeforeEpochSeconds) {
        return queryOne("SELECT 1 FROM twink_invites WHERE code = ? AND created_at >= ? LIMIT 1", pstmt -> {
            pstmt.setString(1, code);
            pstmt.setLong(2, notBeforeEpochSeconds);
        }, rs -> true, false, "Ошибка при проверке кода приглашения");
    }

    public void deleteInvite(String twinkName) {
        update("DELETE FROM twink_invites WHERE twink_name = ?", pstmt -> pstmt.setString(1, twinkName),
                "Ошибка при удалении приглашения твинка");
    }

    public void deleteInvites(UUID ownerUUID) {
        update("DELETE FROM twink_invites WHERE owner_uuid = ?", uuid(ownerUUID),
                "Ошибка при удалении приглашений твинков");
    }

    public synchronized List<SkinProfile> getSkinProfiles(UUID playerUUID) {
        return queryList("SELECT slot, source, input, skin_id, skin_type, variant, texture_value, texture_signature "
                        + "FROM skin_profiles WHERE player_uuid = ? ORDER BY slot",
                uuid(playerUUID), AccountRepository::readSkinProfile, "Ошибка при чтении скинов");
    }

    public SkinProfile getSkinProfile(UUID playerUUID, int slot) {
        return queryOne("SELECT slot, source, input, skin_id, skin_type, variant, texture_value, texture_signature "
                        + "FROM skin_profiles WHERE player_uuid = ? AND slot = ?", pstmt -> {
                    pstmt.setString(1, playerUUID.toString());
                    pstmt.setInt(2, slot);
                }, AccountRepository::readSkinProfile, null, "Ошибка при чтении скина");
    }

    public void saveSkinProfile(UUID playerUUID, SkinProfile profile) {
        String sql = """
            INSERT INTO skin_profiles (player_uuid, slot, source, input, skin_id, skin_type, variant,
                texture_value, texture_signature, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, strftime('%s', 'now'))
            ON CONFLICT(player_uuid, slot) DO UPDATE SET
                source = excluded.source,
                input = excluded.input,
                skin_id = excluded.skin_id,
                skin_type = excluded.skin_type,
                variant = excluded.variant,
                texture_value = excluded.texture_value,
                texture_signature = excluded.texture_signature,
                updated_at = excluded.updated_at
        """;
        update(sql, pstmt -> {
            pstmt.setString(1, playerUUID.toString());
            pstmt.setInt(2, profile.slot());
            pstmt.setString(3, profile.source().name());
            pstmt.setString(4, profile.input());
            pstmt.setString(5, profile.skinId());
            pstmt.setString(6, profile.skinType());
            pstmt.setString(7, profile.variant());
            pstmt.setString(8, profile.textureValue());
            pstmt.setString(9, profile.textureSignature());
        }, "Ошибка при сохранении скина");
    }

    public void deleteSkinProfile(UUID playerUUID, int slot) {
        update("DELETE FROM skin_profiles WHERE player_uuid = ? AND slot = ?", pstmt -> {
            pstmt.setString(1, playerUUID.toString());
            pstmt.setInt(2, slot);
        }, "Ошибка при удалении скина");
    }

    private static SkinProfile readSkinProfile(ResultSet rs) throws SQLException {
        return new SkinProfile(rs.getInt("slot"), SkinSource.valueOf(rs.getString("source")),
                rs.getString("input"), rs.getString("skin_id"), rs.getString("skin_type"),
                rs.getString("variant"), rs.getString("texture_value"), rs.getString("texture_signature"));
    }

    private Path backupDirectory() {
        return dbFile.toPath().getParent().resolve("backups");
    }

    public static String generatedName() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss_SSS"));
    }

    public enum DatabaseFailure {
        INVALID_NAME, BACKUP_MISSING, MYSQL_DISABLED, LOCAL_MISSING, PLAYER_MISSING, AMBIGUOUS_PLAYER
    }

    public static class DatabaseCommandException extends SQLException {
        public final DatabaseFailure reason;

        private DatabaseCommandException(DatabaseFailure reason) {
            super(reason.name());
            this.reason = reason;
        }
    }

    private Path backupFile(String name) throws DatabaseCommandException {
        if (!name.matches("[\\p{L}0-9_-]{1,80}")) throw new DatabaseCommandException(DatabaseFailure.INVALID_NAME);
        return backupDirectory().resolve(name + ".db");
    }

    public List<String> backups() throws IOException {
        if (!Files.isDirectory(backupDirectory())) return List.of();
        try (var files = Files.list(backupDirectory())) {
            return files.filter(Files::isRegularFile).map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(".db")).map(name -> name.substring(0, name.length() - 3))
                    .sorted(java.util.Comparator.reverseOrder()).toList();
        }
    }

    public synchronized String save(String requested) throws SQLException, IOException {
        String name = requested == null ? generatedName() : requested;
        Path destination = backupFile(name);
        Files.createDirectories(backupDirectory());
        Path temporary = Files.createTempFile(backupDirectory(), ".saving-", ".tmp");
        try {
            AccountRepository backup = new AccountRepository(temporary.toFile(), logger, database, false);
            try {
                copyTables(getConnection(), backup.getConnection(), true);
            } finally {
                backup.close();
            }
            Files.move(temporary, destination);
            return name;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public synchronized void restore(String name) throws SQLException, IOException {
        Path file = backupFile(name);
        if (!Files.isRegularFile(file)) throw new DatabaseCommandException(DatabaseFailure.BACKUP_MISSING);
        try (Connection source = DriverManager.getConnection("jdbc:sqlite:" + file.toUri() + "?mode=ro")) {
            copyTables(source, getConnection(), true);
        }
    }

    public synchronized void transfer(boolean importing) throws SQLException {
        if (!mysql) throw new DatabaseCommandException(DatabaseFailure.MYSQL_DISABLED);
        if (importing && !dbFile.isFile()) throw new DatabaseCommandException(DatabaseFailure.LOCAL_MISSING);
        AccountRepository local = new AccountRepository(dbFile, logger, database, false);
        try {
            if (importing) copyTables(local.getConnection(), getConnection(), false);
            else copyTables(getConnection(), local.getConnection(), false);
        } finally {
            local.close();
        }
    }

    private static void copyTables(Connection source, Connection target, boolean replaceAll) throws SQLException {
        source.setAutoCommit(false);
        try {
            target.setAutoCommit(false);
            try {
                for (String table : TABLES) {
                    if (table.equals(LINKED_BANS)) {
                        try (ResultSet tables = source.getMetaData().getTables(source.getCatalog(), null, table, null)) {
                            if (!tables.next()) {
                                // Backups from before linked bans were introduced have no ban metadata.
                                if (replaceAll) try (Statement clear = target.createStatement()) {
                                    clear.executeUpdate("DELETE FROM linked_bans");
                                }
                                continue;
                            }
                        }
                    }
                    try (Statement statement = source.createStatement();
                         ResultSet rows = statement.executeQuery("SELECT * FROM " + table);
                         Statement destination = target.createStatement();
                         ResultSet schema = destination.executeQuery("SELECT * FROM " + table + " WHERE 1=0")) {
                        List<String> columns = new ArrayList<>();
                        for (int i = 1; i <= schema.getMetaData().getColumnCount(); i++) {
                            String column = schema.getMetaData().getColumnName(i);
                            rows.findColumn(column);
                            columns.add(column);
                        }
                        String placeholders = String.join(",", java.util.Collections.nCopies(columns.size(), "?"));
                        String insert = "REPLACE INTO " + table + " (" + String.join(",", columns) + ") VALUES (" + placeholders + ")";
                        try (PreparedStatement write = target.prepareStatement(insert); Statement clear = target.createStatement()) {
                            if (replaceAll) clear.executeUpdate("DELETE FROM " + table);
                            while (rows.next()) {
                                for (int i = 0; i < columns.size(); i++) write.setObject(i + 1, rows.getObject(columns.get(i)));
                                write.executeUpdate();
                            }
                        }
                    }
                }
                target.commit();
            } catch (SQLException | RuntimeException e) {
                rollbackQuietly(target);
                throw e;
            } finally {
                restoreAutoCommit(target);
            }
        } catch (SQLException | RuntimeException e) {
            rollbackQuietly(source);
            throw e;
        } finally {
            restoreAutoCommit(source);
        }
    }

    private static void rollbackQuietly(Connection conn) {
        try {
            if (conn != null && !conn.isClosed()) {
                conn.rollback();
            }
        } catch (SQLException ignored) {
        }
    }

    private static void restoreAutoCommit(Connection conn) {
        try {
            if (conn != null && !conn.isClosed()) {
                conn.setAutoCommit(true);
            }
        } catch (SQLException ignored) {
        }
    }

    public record DeletedPlayerInfo(UUID uuid, String name, String discordId, List<TwinkRow> twinks) {
    }

    public synchronized DeletedPlayerInfo deletePlayer(String name) throws SQLException {
        Connection db = getConnection();
        db.setAutoCommit(false);
        try (PreparedStatement lookup = db.prepareStatement("SELECT player_uuid, player_name, binding_type, binding_id, owner_uuid FROM accounts WHERE LOWER(player_name)=LOWER(?)")) {
            lookup.setString(1, name);
            String id;
            String storedName;
            String discordId = null;
            try (ResultSet rows = lookup.executeQuery()) {
                if (!rows.next()) throw new DatabaseCommandException(DatabaseFailure.PLAYER_MISSING);
                id = rows.getString("player_uuid");
                storedName = rows.getString("player_name");
                String bType = rows.getString("binding_type");
                String bId = rows.getString("binding_id");
                String owner = rows.getString("owner_uuid");
                if (owner == null && "discord".equalsIgnoreCase(bType) && bId != null && !bId.isBlank()) {
                    discordId = bId;
                }
                if (rows.next()) throw new DatabaseCommandException(DatabaseFailure.AMBIGUOUS_PLAYER);
            }
            List<TwinkRow> twinks = new ArrayList<>();
            try (PreparedStatement twinkQuery = db.prepareStatement("SELECT player_uuid, player_name FROM accounts WHERE owner_uuid=?")) {
                twinkQuery.setString(1, id);
                try (ResultSet rs = twinkQuery.executeQuery()) {
                    while (rs.next()) {
                        twinks.add(new TwinkRow(UUID.fromString(rs.getString("player_uuid")), rs.getString("player_name")));
                    }
                }
            }
            try (PreparedStatement account = db.prepareStatement("DELETE FROM accounts WHERE player_uuid=?")) {
                account.setString(1, id);
                if (account.executeUpdate() != 1) throw new DatabaseCommandException(DatabaseFailure.PLAYER_MISSING);
            }
            for (String sql : List.of("DELETE FROM skin_profiles WHERE player_uuid=?", "DELETE FROM activerole WHERE player_uuid=?",
                    "DELETE FROM twink_invites WHERE owner_uuid=?",
                    "DELETE FROM linked_bans WHERE player_uuid=? OR source_uuid=?",
                    "UPDATE accounts SET owner_uuid=NULL, bound=0, binding_id=NULL, binding_type=NULL, last_confirmed_ip=NULL, last_confirmed_at=0, pending_code=NULL, pending_code_created_at=0 WHERE owner_uuid=?")) {
                try (PreparedStatement delete = db.prepareStatement(sql)) {
                    delete.setString(1, id);
                    if (sql.contains("source_uuid=?")) {
                        delete.setString(2, id);
                    }
                    delete.executeUpdate();
                }
            }
            try (PreparedStatement invites = db.prepareStatement("DELETE FROM twink_invites WHERE LOWER(twink_name)=LOWER(?) OR LOWER(real_name)=LOWER(?)")) {
                invites.setString(1, name);
                invites.setString(2, name);
                invites.executeUpdate();
            }
            db.commit();
            return new DeletedPlayerInfo(UUID.fromString(id), storedName != null ? storedName : name, discordId, twinks);
        } catch (SQLException | RuntimeException e) {
            rollbackQuietly(db);
            throw e;
        } finally {
            restoreAutoCommit(db);
        }
    }

    public synchronized void close() {
        try {
            if (connection != null && !connection.isClosed()) {
                connection.close();
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, "Ошибка при закрытии соединения", e);
        }
    }
}
