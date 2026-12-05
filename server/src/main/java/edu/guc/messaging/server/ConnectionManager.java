package edu.guc.messaging.server;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Thread-safe registry of all live sessions. OWNER: Member A. */
public final class ConnectionManager {

    private final Map<String, ClientSession> bySessionId =
        new ConcurrentHashMap<>();

    public void add(ClientSession s) {
        bySessionId.put(s.id(), s);
    }

    public ClientSession remove(String sessionId) {
        return bySessionId.remove(sessionId);
    }

    public ClientSession get(String sessionId) {
        return bySessionId.get(sessionId);
    }

    public Collection<ClientSession> all() {
        return bySessionId.values();
    }

    public int count() {
        return bySessionId.size();
    }

    /** ALL sessions logged in as this username (the same user can be on a phone and a laptop). */
    public List<ClientSession> findAllByUsername(String username) {
        if (username == null) return List.of();
        return bySessionId
            .values()
            .stream()
            .filter(s -> username.equals(s.username()))
            .toList();
    }
}
