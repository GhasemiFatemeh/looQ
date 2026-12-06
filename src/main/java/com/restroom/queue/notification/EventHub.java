package com.restroom.queue.notification;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Component
public class EventHub {
    record Client(String user, Instant expiresAt, long version, SseEmitter emitter) {
    }

    private final Set<Client> clients = ConcurrentHashMap.newKeySet();
    private final AtomicLong ids = new AtomicLong();
    private final JdbcTemplate db;
    private final Clock clock;

    public EventHub(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    public SseEmitter subscribe(String user, Instant expiry, long version, Object dashboard) {
        var emitter = new SseEmitter(Math.max(1000, Duration.between(clock.instant(), expiry).toMillis()));
        var client = new Client(user, expiry, version, emitter);
        clients.add(client);
        emitter.onCompletion(() -> clients.remove(client));
        emitter.onTimeout(() -> clients.remove(client));
        emitter.onError(e -> clients.remove(client));
        send(client, "DASHBOARD_UPDATED", dashboard);
        return emitter;
    }

    public void afterCommit(String name, String user, Object data) {
        if (!TransactionSynchronizationManager.isSynchronizationActive())
            throw new IllegalStateException("Events require a transaction");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                broadcast(name, user, data);
                if (!name.equals("DASHBOARD_UPDATED"))
                    broadcast("DASHBOARD_UPDATED", null, Map.of("resyncRequired", true, "serverTime", clock.instant()));
            }
        });
    }

    boolean valid(Client c) {
        if (!clock.instant().isBefore(c.expiresAt())) return false;
        return db.queryForObject("select count(*) from app_user where id=? and enabled=1 and token_version=?", Integer.class, c.user(), c.version()) == 1;
    }

    void send(Client c, String name, Object data) {
        try {
            if (!valid(c)) {
                c.emitter().complete();
                clients.remove(c);
                return;
            }
            c.emitter().send(SseEmitter.event().id(Long.toString(ids.incrementAndGet())).name(name).data(data));
        } catch (Exception e) {
            clients.remove(c);
            c.emitter().complete();
        }
    }

    void broadcast(String name, String user, Object data) {
        for (var c : clients) if (user == null || user.equals(c.user())) send(c, name, data);
    }

    @Scheduled(fixedDelayString = "${app.sse.heartbeat-interval:15s}")
    public void heartbeat() {
        broadcast("HEARTBEAT", null, Map.of("serverTime", clock.instant()));
    }
}
