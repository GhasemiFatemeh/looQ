package com.restroom.queue.notification.sms;

import java.time.*;
import java.util.*;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

@Service
public class TurnSms {
    private static final Logger log = LoggerFactory.getLogger(TurnSms.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final JdbcTemplate db;
    private final RestClient client;
    private final boolean enabled;
    private final String endpoint;
    private final String type;
    private final int priority, ttl;
    private final Clock clock;
    private final String authHeader, authValue;

    @org.springframework.beans.factory.annotation.Autowired
    public TurnSms(JdbcTemplate db, Clock clock, @Value("${app.sms.enabled:false}") boolean enabled, @Value("${app.sms.endpoint:http://192.168.16.102:8001/sms-gateway-api/resources/messenger/send}") String endpoint, @Value("${app.sms.message-type:NOTIFICATION}") String type, @Value("${app.sms.priority:5}") int priority, @Value("${app.sms.ttl:3}") int ttl, @Value("${app.sms.auth-header-name:Authorization}") String authHeader, @Value("${app.sms.auth-header-value:}") String authValue) {
        this.db = db;
        this.clock = clock;
        this.enabled = enabled;
        this.endpoint = endpoint;
        this.type = type;
        this.priority = priority;
        this.ttl = ttl;
        this.authHeader = authHeader;
        this.authValue = authValue;
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofSeconds(5));
        client = RestClient.builder().requestFactory(factory).build();
    }

    public TurnSms(JdbcTemplate db, Clock clock, boolean enabled, String endpoint, String type, int priority, int ttl) {
        this(db, clock, enabled, endpoint, type, priority, ttl, "Authorization", "");
    }

    public void enqueue(String reservationId) {
        if (!enabled) return;
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("SMS enqueue requires queue transaction");
        var rows = db.queryForList("select r.version,r.ticket_number,u.mobile_number from reservation r join app_user u on u.id=r.user_id where r.id=? and r.status='READY'", reservationId);
        if (rows.isEmpty()) return;
        var row = rows.getFirst();
        long version = ((Number) row.get("VERSION")).longValue();
        String id = "ready-" + reservationId + "-" + version;
        String message = message((String) row.get("TICKET_NUMBER"));
        db.update("insert into sms_outbox(id,reservation_id,ready_version,mobile_number,message_text,status) values(?,?,?,?,?,?)", id, reservationId, version, row.get("MOBILE_NUMBER"), message, row.get("MOBILE_NUMBER") == null ? "SKIPPED" : "PENDING");
    }

    public static String message(String ticket) {
        return "سامانه LooQ\nنوبت شما با کد " + ticket + " رسیده است. لطفاً پیش از پایان مهلت ورود، به سامانه مراجعه و ورود خود را تأیید کنید.";
    }

    @Scheduled(fixedDelayString = "${app.sms.poll-interval:2s}")
    public void dispatch() {
        if (!enabled) return;
        // An interrupted/in-flight delivery is ambiguous: do not automatically resend it.
        db.update("update sms_outbox set status='UNKNOWN',updated_at=current_timestamp where status='SENDING' and updated_at<current_timestamp-interval '1 minute'");
        for (String id : db.queryForList("select id from sms_outbox where status='PENDING' order by created_at,id limit 10", String.class))
            deliver(id);
    }

    public void deliver(String id) {
        if (db.update("update sms_outbox set status='SENDING',updated_at=current_timestamp where id=? and status='PENDING'", id) != 1)
            return;
        var rows = db.queryForList("select s.mobile_number,s.message_text,s.ready_version,r.status,r.version,r.expires_at,u.enabled from sms_outbox s join reservation r on r.id=s.reservation_id join app_user u on u.id=r.user_id where s.id=?", id);
        if (rows.isEmpty()) return;
        var row = rows.getFirst();
        var expiry = db.queryForObject("select r.expires_at from reservation r join sms_outbox s on s.reservation_id=r.id where s.id=?", OffsetDateTime.class, id);
        if (!"READY".equals(row.get("STATUS")) || ((Number) row.get("VERSION")).longValue() != ((Number) row.get("READY_VERSION")).longValue() || expiry == null || !clock.instant().isBefore(expiry.toInstant())) {
            status(id, "EXPIRED");
            return;
        }
        if (((Number) row.get("ENABLED")).intValue() != 1 || row.get("MOBILE_NUMBER") == null) {
            status(id, "SKIPPED");
            return;
        }
        String result = sendToGateway(id, (String) row.get("MESSAGE_TEXT"), (String) row.get("MOBILE_NUMBER"));
        log.info("Messenger gateway result: outboxId={}, outboxStatus={}", id, result);
        status(id, result);
    }

    private String sendToGateway(String outboxId, String text, String mobile) {
        long started = System.nanoTime();
        try {
            byte[] requestBody = json.writeValueAsBytes(payload(text, mobile, priority, ttl, type));
            String loggedRequest = new String(requestBody, StandardCharsets.UTF_8).replace(mobile, "[REDACTED]");
            log.info("Messenger gateway request: outboxId={}, method=POST, url={}, payloadBytes={}, authConfigured={}, body={}",
                    outboxId, endpoint, requestBody.length, !authValue.isBlank(), safeLog(loggedRequest, mobile));

            return client.post()
                    .uri(endpoint)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .contentLength(requestBody.length)
                    .headers(headers -> {
                        if (!authValue.isBlank()) headers.set(authHeader, authValue);
                    })
                    .body(requestBody)
                    .exchange((request, response) -> {
                        String responseBody = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
                        log.info("Messenger gateway response: outboxId={}, httpStatus={}, contentType={}, server={}, elapsedMs={}, body={}",
                                outboxId, response.getStatusCode().value(), response.getHeaders().getContentType(),
                                safeLog(response.getHeaders().getFirst("Server"), mobile), elapsedMillis(started), safeLog(responseBody, mobile));

                        if (!response.getStatusCode().is2xxSuccessful()) return "FAILED";
                        return responseStatus(outboxId, responseBody);
                    });
        } catch (Exception e) {
            log.warn("Messenger gateway failure: outboxId={}, exceptionType={}, causeType={}, elapsedMs={}",
                    outboxId, e.getClass().getSimpleName(), e.getCause() == null ? "none" : e.getCause().getClass().getSimpleName(), elapsedMillis(started));
            return "UNKNOWN";
        }
    }

    private String responseStatus(String outboxId, String responseBody) {
        if (responseBody.isBlank()) return "UNKNOWN";
        try {
            String sendingStatus = json.readTree(responseBody).path("sendingStatus").asText();
            return switch (sendingStatus) {
                case "SUCCESS" -> "ACCEPTED";
                case "FAILED" -> "FAILED";
                default -> "UNKNOWN";
            };
        } catch (Exception e) {
            log.warn("Messenger gateway invalid JSON response: outboxId={}", outboxId);
            return "UNKNOWN";
        }
    }

    private static long elapsedMillis(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    private String safeLog(String text, String mobile) {
        if (text == null) return "";
        if (!authValue.isBlank()) {
            text = text.replace(authValue, "[REDACTED]");
            String token = authValue.replaceFirst("(?i)^Bearer\\s+", "");
            if (!token.isBlank()) text = text.replace(token, "[REDACTED]");
        }
        if (mobile != null && !mobile.isBlank()) text = text.replace(mobile, "[REDACTED]");
        text = text.replaceAll("[\\r\\n\\t\\p{Cntrl}]", " ");
        return text.length() > 4000 ? text.substring(0, 4000) + "...[truncated]" : text;
    }

    public static Map<String, Object> payload(String text, String mobile, int priority, int ttl, String type) {
        return Map.of("messageText", text, "mobileNumber", mobile, "priorityNumber", priority, "ttl", ttl, "messageType", type);
    }

    private void status(String id, String state) {
        db.update("update sms_outbox set status=?,updated_at=current_timestamp where id=?", state, id);
    }
}

