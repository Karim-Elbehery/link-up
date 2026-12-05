package edu.guc.messaging.storage;

import edu.guc.messaging.protocol.Message;
import java.util.List;

/** Messages table access. OWNER: Member B. */
public final class MessageRepository {

    @SuppressWarnings("unused")
    private final Database db;

    public MessageRepository(Database db) {
        this.db = db;
    }

    /** TODO (B): INSERT; msg_id is the primary key, so a duplicate insert = duplicate message. */
    public boolean save(Message message) {
        throw new UnsupportedOperationException("TODO Member B");
    }

    /** TODO (B): all messages where sender OR recipient is this user, with seq > afterSeq, ordered by seq. */
    public List<Message> findForUserAfter(String user, long afterSeq) {
        throw new UnsupportedOperationException("TODO Member B");
    }

    /** TODO (B): next GLOBAL sequence number (1, 2, 3, ...). Tip: AtomicLong initialised from MAX(seq). */
    public long nextSeq() {
        throw new UnsupportedOperationException("TODO Member B");
    }
}
