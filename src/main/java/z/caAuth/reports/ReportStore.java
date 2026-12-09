package z.caAuth.reports;

import z.caAuth.account.BindingType;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;


public final class ReportStore implements AutoCloseable {
    private final Connection db;
    public record Evidence(long id, String name, byte[] bytes) {}
    public record Delivery(long id, BindingType platform, String user, long report, String kind, int attempts) {}
    public ReportStore(Path path) throws SQLException {
        db = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath());
        try (Statement s = db.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL"); s.execute("PRAGMA synchronous=FULL"); s.execute("PRAGMA foreign_keys=ON"); s.execute("PRAGMA busy_timeout=5000");
            s.execute("CREATE TABLE IF NOT EXISTS reports(id INTEGER PRIMARY KEY AUTOINCREMENT,platform TEXT NOT NULL,reporter_id TEXT NOT NULL,account TEXT NOT NULL,reporter TEXT NOT NULL,offender TEXT NOT NULL DEFAULT '',description TEXT NOT NULL DEFAULT '',status TEXT NOT NULL DEFAULT 'DRAFT',decision TEXT NOT NULL DEFAULT '',duration INTEGER NOT NULL DEFAULT 0,moderator TEXT NOT NULL DEFAULT '',ticket TEXT NOT NULL DEFAULT '',chat_admin TEXT NOT NULL DEFAULT '',created INTEGER NOT NULL)");
            s.execute("CREATE TABLE IF NOT EXISTS report_evidence(id INTEGER PRIMARY KEY AUTOINCREMENT,report INTEGER NOT NULL REFERENCES reports(id),name TEXT NOT NULL,data BLOB NOT NULL)");
            s.execute("CREATE TABLE IF NOT EXISTS report_preferences(platform TEXT,user TEXT,enabled INTEGER NOT NULL,PRIMARY KEY(platform,user))");
            s.execute("CREATE TABLE IF NOT EXISTS report_delivery(id INTEGER PRIMARY KEY AUTOINCREMENT,platform TEXT,user TEXT,report INTEGER,kind TEXT,attempts INTEGER NOT NULL DEFAULT 0,next_attempt_at INTEGER NOT NULL DEFAULT 0,UNIQUE(platform,user,report,kind))");
            s.execute("CREATE TABLE IF NOT EXISTS report_chat(id INTEGER PRIMARY KEY AUTOINCREMENT,report INTEGER NOT NULL,sender TEXT NOT NULL,text TEXT NOT NULL,created INTEGER NOT NULL)");
            boolean hasReason = false;
            boolean hasIncidentTime = false;
            boolean hasClosedAt = false;
            try (ResultSet columns = s.executeQuery("PRAGMA table_info(reports)")) {
                while(columns.next()) {
                    if(columns.getString("name").equals("reason")) hasReason=true;
                    if(columns.getString("name").equals("incident_time")) hasIncidentTime=true;
                    if(columns.getString("name").equals("closed_at")) hasClosedAt=true;
                }
            }
            if (!hasReason) s.execute("ALTER TABLE reports ADD COLUMN reason TEXT NOT NULL DEFAULT ''");
            if(!hasIncidentTime) s.execute("ALTER TABLE reports ADD COLUMN incident_time TEXT NOT NULL DEFAULT ''");
            if(!hasClosedAt) s.execute("ALTER TABLE reports ADD COLUMN closed_at INTEGER NOT NULL DEFAULT 0");

            boolean hasAttempts = false;
            boolean hasNextAttempt = false;
            try (ResultSet columns = s.executeQuery("PRAGMA table_info(report_delivery)")) {
                while (columns.next()) {
                    if (columns.getString("name").equals("attempts")) hasAttempts = true;
                    if (columns.getString("name").equals("next_attempt_at")) hasNextAttempt = true;
                }
            }
            if (!hasAttempts) s.execute("ALTER TABLE report_delivery ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0");
            if (!hasNextAttempt) s.execute("ALTER TABLE report_delivery ADD COLUMN next_attempt_at INTEGER NOT NULL DEFAULT 0");

            s.execute("CREATE INDEX IF NOT EXISTS reports_owner ON reports(platform,reporter_id,status)");
        }
    }
    public int update(String sql, Object... values) throws SQLException {
        try (PreparedStatement s = db.prepareStatement(sql)) { bind(s, values); return s.executeUpdate(); }
    }
    private static void bind(PreparedStatement s, Object[] values) throws SQLException {
        for (int i=0;i<values.length;i++) s.setObject(i+1, values[i]);
    }
    public long scalar(String sql, Object... values) throws SQLException {
        try (PreparedStatement s = db.prepareStatement(sql)) { bind(s,values); try(ResultSet r=s.executeQuery()) { return r.next()?r.getLong(1):0; } }
    }
    public Report find(long id) throws SQLException { return query("SELECT * FROM reports WHERE id=?",id).stream().findFirst().orElse(null); }
    public List<Report> query(String sql, Object... values) throws SQLException {
        List<Report> out = new ArrayList<>();
        try(PreparedStatement s=db.prepareStatement(sql)) { bind(s,values); try(ResultSet r=s.executeQuery()) {
            while(r.next()) out.add(new Report(r.getLong("id"),BindingType.valueOf(r.getString("platform")),r.getString("reporter_id"),UUID.fromString(r.getString("account")),r.getString("reporter"),r.getString("offender"),r.getString("description"),r.getString("status"),r.getString("decision"),r.getLong("duration"),r.getString("reason"),r.getString("moderator"),r.getString("ticket"),r.getString("chat_admin"),r.getLong("created"),r.getString("incident_time"),r.getLong("closed_at")));
        }} return out;
    }
    public List<Evidence> evidence(long report) throws SQLException {
        List<Evidence> out = new ArrayList<>();
        try(PreparedStatement s=db.prepareStatement("SELECT * FROM report_evidence WHERE report=? ORDER BY id")) { s.setLong(1,report); try(ResultSet r=s.executeQuery()) { while(r.next()) out.add(new Evidence(r.getLong("id"),r.getString("name"),r.getBytes("data"))); }} return out;
    }
    public void queue(BindingType p,String user,long report,String kind) throws SQLException { update("INSERT OR IGNORE INTO report_delivery(platform,user,report,kind) VALUES(?,?,?,?)",p.name(),user,report,kind); }
    public int discardLegacyDeliveries() throws SQLException {
        return update("DELETE FROM report_delivery WHERE coalesce(platform,'')<>'DISCORD' OR coalesce(kind,'') NOT IN ('new','result','delete')");
    }

    public List<Delivery> deliveries() throws SQLException {
        List<Delivery> out = new ArrayList<>();
        try (PreparedStatement s = db.prepareStatement(
                "SELECT * FROM report_delivery WHERE next_attempt_at <= ? ORDER BY next_attempt_at ASC, id ASC LIMIT 100")) {
            s.setLong(1, System.currentTimeMillis());
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    out.add(new Delivery(r.getLong("id"), BindingType.valueOf(r.getString("platform")),
                            r.getString("user"), r.getLong("report"), r.getString("kind"), r.getInt("attempts")));
                }
            }
        }
        return out;
    }

    public void recordDeliveryFailure(long id, int attempts, long nextAttemptAt) throws SQLException {
        update("UPDATE report_delivery SET attempts=?, next_attempt_at=? WHERE id=?", attempts, nextAttemptAt, id);
    }

    public void transaction(SqlAction action) throws Exception {
        db.setAutoCommit(false);
        try {
            action.run();
            db.commit();
        } catch (Exception e) {
            try {
                db.rollback();
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        } finally {
            try {
                db.setAutoCommit(true);
            } catch (SQLException ignored) {
            }
        }
    }
    @FunctionalInterface public interface SqlAction { void run() throws Exception; }
    @Override public void close() throws SQLException { db.close(); }
}
