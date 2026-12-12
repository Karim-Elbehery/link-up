package edu.guc.messaging.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.guc.messaging.protocol.Message;
import edu.guc.messaging.protocol.MessageType;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MessageRepositoryTest {

    @TempDir
    Path dir;

    private Message msg(String id, String from, String to, long seq) {
        return new Message(id, MessageType.CHAT, from, to, seq, 1L, "hi " + id);
    }

    @Test
    void saveRejectsDuplicateAndReplayIsOrdered() throws Exception {
        try (Database db = new Database(dir.resolve("t.db").toString())) {
            MessageRepository repo = new MessageRepository(db);

            assertTrue(repo.save(msg("m1", "ali", "sara", repo.nextSeq())));
            assertFalse(repo.save(msg("m1", "ali", "sara", repo.nextSeq()))); // duplicate
            assertTrue(repo.save(msg("m2", "sara", "ali", repo.nextSeq())));
            assertTrue(repo.save(msg("m3", "omar", "sara", repo.nextSeq())));

            List<Message> forAli = repo.findForUserAfter("ali", 0);
            assertEquals(
                List.of("m1", "m2"),
                forAli.stream().map(Message::msgId).toList()
            );
            assertEquals(1, repo.findForUserAfter("ali", 2).size()); // only m2 (seq 3)
        }
    }

    @Test
    void nonDuplicateConstraintViolationIsNotSilentlyIgnored() throws Exception {
        try (Database db = new Database(dir.resolve("bad.db").toString())) {
            MessageRepository repo = new MessageRepository(db);
            // body is NOT NULL; INSERT OR IGNORE used to hide this as a fake "duplicate".
            Message bad = new Message(
                "bad",
                MessageType.CHAT,
                "ali",
                "sara",
                repo.nextSeq(),
                1L,
                null
            );
            assertThrows(IllegalStateException.class, () -> repo.save(bad));
            assertTrue(repo.findForUserAfter("ali", 0).isEmpty());
        }
    }

    @Test
    void seqContinuesAfterRestart() throws Exception {
        String path = dir.resolve("r.db").toString();
        try (Database db = new Database(path)) {
            MessageRepository repo = new MessageRepository(db);
            repo.save(msg("m1", "ali", "sara", repo.nextSeq())); // seq 1
            repo.save(msg("m2", "ali", "sara", repo.nextSeq())); // seq 2
        }
        try (Database db = new Database(path)) {
            assertEquals(3, new MessageRepository(db).nextSeq());
        }
    }
}
