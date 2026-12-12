package edu.guc.messaging.storage;

import edu.guc.messaging.protocol.Message;
import edu.guc.messaging.protocol.MessageType;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** Messages table access. OWNER: Member B. */
public final class MessageRepository {

    private final Database db;
    private final AtomicLong seqCounter;

    public MessageRepository(Database db) {
        this.db = db;
        // Continue numbering after a restart instead of going back to 1.
        this.seqCounter = new AtomicLong(loadMaxSeq());
    }

    /** Next GLOBAL sequence number. Atomic, so two simultaneous senders never get the same one. */
    public long nextSeq() {
        return seqCounter.incrementAndGet();
    }

    /** INSERT; returns false if this msg_id already exists (= duplicate message). */
    public boolean save(Message m) {
        String sql =
            "INSERT INTO messages(msg_id, seq, sender, recipient, body, sent_at) " +
            "VALUES (?,?,?,?,?,?) ON CONFLICT(msg_id) DO NOTHING";
        synchronized (db.connection()) {
            try (PreparedStatement ps = db.connection().prepareStatement(sql)) {
                ps.setString(1, m.msgId());
                ps.setLong(2, m.seq());
                ps.setString(3, m.from());
                ps.setString(4, m.to());
                ps.setString(5, m.body());
                ps.setLong(6, m.timestamp());
                // 0 rows = duplicate msg_id only; any other constraint violation throws.
                return ps.executeUpdate() == 1;
            } catch (SQLException e) {
                throw new IllegalStateException("save failed", e);
            }
        }
    }

    /** Everything this user sent or received with seq > afterSeq, oldest first. */
    public List<Message> findForUserAfter(String user, long afterSeq) {
        String sql =
            "SELECT msg_id, seq, sender, recipient, body, sent_at FROM messages " +
            "WHERE (sender = ? OR recipient = ?) AND seq > ? ORDER BY seq";
        List<Message> out = new ArrayList<>();
        synchronized (db.connection()) {
            try (PreparedStatement ps = db.connection().prepareStatement(sql)) {
                ps.setString(1, user);
                ps.setString(2, user);
                ps.setLong(3, afterSeq);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(
                            new Message(
                                rs.getString("msg_id"),
                                MessageType.CHAT,
                                rs.getString("sender"),
                                rs.getString("recipient"),
                                rs.getLong("seq"),
                                rs.getLong("sent_at"),
                                rs.getString("body")
                            )
                        );
                    }
                }
            } catch (SQLException e) {
                throw new IllegalStateException("query failed", e);
            }
        }
        return out;
    }

    private long loadMaxSeq() {
        synchronized (db.connection()) {
            try (
                Statement st = db.connection().createStatement();
                ResultSet rs = st.executeQuery(
                    "SELECT COALESCE(MAX(seq), 0) FROM messages"
                )
            ) {
                return rs.next() ? rs.getLong(1) : 0;
            } catch (SQLException e) {
                throw new IllegalStateException("cannot read max seq", e);
            }
        }
    }
}
