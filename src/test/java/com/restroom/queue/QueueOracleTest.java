package com.restroom.queue;

import static com.restroom.queue.reservation.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import com.restroom.queue.dashboard.DashboardService;
import com.restroom.queue.reservation.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "RUN_ORACLE_TESTS", matches = "true")
class QueueOracleTest {
  static final String password = UUID.randomUUID().toString().replace("-", "");
  static GenericContainer<?> oracle;
  static com.sun.net.httpserver.HttpServer smsGateway;
  static java.util.concurrent.atomic.AtomicInteger smsCalls =
      new java.util.concurrent.atomic.AtomicInteger();

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry r) {
    try {
      smsGateway =
          com.sun.net.httpserver.HttpServer.create(
              new java.net.InetSocketAddress("127.0.0.1", 0), 0);
      smsGateway.createContext(
          "/send",
          exchange -> {
            exchange.getRequestBody().readAllBytes();
            if (!"test-only-token"
                .equals(exchange.getRequestHeaders().getFirst("X-Security-Token"))) {
              exchange.sendResponseHeaders(401, -1);
              exchange.close();
              return;
            }
            smsCalls.incrementAndGet();
            byte[] response =
                "{\"sendingStatus\":\"SUCCESS\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
          });
      smsGateway.start();
    } catch (java.io.IOException e) {
      throw new RuntimeException(e);
    }
    r.add("app.sms.enabled", () -> "true");
    r.add("app.sms.auth-header-name", () -> "X-Security-Token");
    r.add("app.sms.auth-header-value", () -> "test-only-token");
    r.add(
        "app.sms.endpoint",
        () -> "http://127.0.0.1:" + smsGateway.getAddress().getPort() + "/send");
    r.add("app.sms.poll-interval", () -> "1h");
    oracle =
        new GenericContainer<>("ghcr.io/gvenzl/oracle-free:23-slim")
            .withEnv("ORACLE_PASSWORD", password)
            .withEnv("APP_USER", "QUEUE_TEST")
            .withEnv("APP_USER_PASSWORD", password)
            .withExposedPorts(1521)
            .waitingFor(
                Wait.forLogMessage(".*DATABASE IS READY TO USE!.*", 1)
                    .withStartupTimeout(Duration.ofMinutes(10)));
    oracle.start();
    r.add(
        "spring.datasource.url",
        () ->
            "jdbc:oracle:thin:@//"
                + oracle.getHost()
                + ":"
                + oracle.getMappedPort(1521)
                + "/FREEPDB1");
    r.add("spring.datasource.username", () -> "QUEUE_TEST");
    r.add("spring.datasource.password", () -> password);
    r.add("app.auth.secret", () -> Base64.getEncoder().encodeToString(new byte[48]));
    r.add("app.queue.scheduler-interval", () -> "1h");
  }

  @Autowired QueueService queue;
  @Autowired QueueStore store;
  @Autowired AuthService auth;
  @Autowired JdbcTemplate db;
  @Autowired DashboardService dashboard;
  @Autowired com.restroom.queue.notification.sms.TurnSms sms;
  @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;

  @BeforeEach
  void clean() {
    smsCalls.set(0);
    db.update("delete from admin_audit");
    db.update("delete from extension_request");
    db.update("delete from reservation");
    db.update("update restroom set status='AVAILABLE'");
    db.update("delete from refresh_token");
    db.update("delete from app_user");
  }

  @AfterAll
  static void stop() {
    if (oracle != null) oracle.stop();
    if (smsGateway != null) smsGateway.stop(0);
  }

  String user() {
    String name = "test" + UUID.randomUUID().toString().replace("-", "");
    @SuppressWarnings("unchecked")
    var r =
        (Map<String, Object>)
            auth.register(
                new AuthApi.Register("Test", "User", name, "password123", "password123", null));
    return (String) r.get("ID");
  }

  String admin() {
    String id = user();
    db.update("update app_user set role='ADMIN' where id=?", id);
    return id;
  }

  @Test
  void firstNamesInQueuesAndOccupiedRoom() {
    String occupant = user(), waiting = user();
    db.update("update app_user set first_name=? where id=?", "علی", occupant);
    db.update("update app_user set first_name=? where id=?", "سارا", waiting);
    var reservation = create(occupant, RestroomPreference.IRANIAN);
    create(waiting, RestroomPreference.IRANIAN);
    assertNull(dashboard.room(waiting, 1).occupantFirstName());
    queue.start(occupant, reservation.id());
    var snapshot = dashboard.dashboard(waiting);
    assertEquals("علی", snapshot.restrooms().getFirst().occupantFirstName());
    assertEquals("سارا", snapshot.queueEntries().getFirst().firstName());
    assertEquals("سارا", dashboard.room(waiting, 1).queueEntries().getFirst().firstName());
    queue.complete(occupant, reservation.id());
    assertNull(dashboard.room(waiting, 1).occupantFirstName());
  }

  ReservationView create(String user, RestroomPreference p) {
    return queue.create(user, p, 2);
  }

  @Test
  void lifecycleAndFifo() {
    String a = user(), b = user();
    var first = create(a, RestroomPreference.IRANIAN);
    assertEquals("READY", first.status());
    var second = create(b, RestroomPreference.IRANIAN);
    assertEquals("WAITING", second.status());
    queue.start(a, first.id());
    queue.complete(a, first.id());
    assertEquals("READY", store.get(second.id()).status());
    assertThrows(Failure.class, () -> queue.complete(a, first.id()));
    assertEquals("READY", store.get(second.id()).status());
  }

  @Test
  void anyIsAssignedOnce() {
    var a = create(user(), RestroomPreference.ANY);
    var b = create(user(), RestroomPreference.ANY);
    assertNotEquals(a.restroomId(), b.restroomId());
    assertEquals(2, store.active().size());
  }

  @Test
  void ownershipAndActiveUniqueness() {
    String a = user(), b = user();
    var first = create(a, RestroomPreference.WESTERN);
    assertThrows(Failure.class, () -> create(a, RestroomPreference.IRANIAN));
    assertThrows(Failure.class, () -> queue.start(b, first.id()));
  }

  @Test
  void cancelPromotes() {
    String a = user();
    var first = create(a, RestroomPreference.WESTERN);
    var next = create(user(), RestroomPreference.WESTERN);
    queue.cancel(a, first.id());
    assertEquals("READY", store.get(next.id()).status());
  }

  @Test
  void waitingCancellation() {
    String a = user(), b = user();
    create(a, RestroomPreference.IRANIAN);
    var next = create(b, RestroomPreference.IRANIAN);
    queue.cancel(b, next.id());
    assertEquals("CANCELED", store.get(next.id()).status());
  }

  @Test
  void expirationDoesNotReleaseOccupied() {
    String a = user();
    var first = create(a, RestroomPreference.IRANIAN);
    queue.start(a, first.id());
    db.update(
        "update reservation set estimated_end_at=systimestamp-interval '2' minute where id=?",
        first.id());
    queue.tick();
    assertEquals("IN_USE", store.get(first.id()).status());
    assertTrue(dashboard.dashboard(a).restrooms().getFirst().overtime());
  }

  @Test
  void readyExpiration() {
    String a = user();
    var first = create(a, RestroomPreference.IRANIAN);
    var next = create(user(), RestroomPreference.IRANIAN);
    db.update(
        "update reservation set expires_at=systimestamp-interval '1' minute where id=?",
        first.id());
    assertThrows(Failure.class, () -> queue.start(a, first.id()));
    queue.tick();
    assertEquals("EXPIRED", store.get(first.id()).status());
    assertEquals("READY", store.get(next.id()).status());
  }

  @Test
  void idempotentExtension() {
    String a = user();
    var r = create(a, RestroomPreference.WESTERN);
    queue.start(a, r.id());
    queue.extend(a, r.id(), "same-key");
    queue.extend(a, r.id(), "same-key");
    assertEquals(7, store.get(r.id()).estimatedDurationMinutes());
  }

  @Test
  void preferenceMovesToTail() {
    create(user(), RestroomPreference.IRANIAN);
    String a = user();
    var r = create(a, RestroomPreference.IRANIAN);
    var later = create(user(), RestroomPreference.IRANIAN);
    queue.preference(a, r.id(), RestroomPreference.IRANIAN);
    assertTrue(store.get(r.id()).queueSequence() > later.queueSequence());
  }

  @Test
  void maintenanceReallocatesAndAudit() {
    String admin = admin(), a = user();
    var r = create(a, RestroomPreference.ANY);
    queue.maintenance(admin, r.restroomId(), RestroomStatus.CLEANING);
    assertEquals("READY", store.get(r.id()).status());
    assertNotEquals(r.restroomId(), store.get(r.id()).restroomId());
    assertEquals(1, db.queryForObject("select count(*) from admin_audit", Integer.class));
  }

  @Test
  void occupiedMaintenanceAndOverride() {
    String admin = admin(), a = user();
    var r = create(a, RestroomPreference.IRANIAN);
    queue.start(a, r.id());
    assertThrows(Failure.class, () -> queue.maintenance(admin, 1, RestroomStatus.CLEANING));
    assertThrows(Failure.class, () -> queue.forceComplete(admin, r.id(), false, "test"));
    queue.forceComplete(admin, r.id(), true, "Physical vacancy verified");
    assertEquals("COMPLETED", store.get(r.id()).status());
  }

  @Test
  void concurrentSameUser() throws Exception {
    String a = user();
    try (var pool = Executors.newFixedThreadPool(2)) {
      var gate = new CountDownLatch(1);
      Callable<Boolean> action =
          () -> {
            gate.await();
            try {
              create(a, RestroomPreference.ANY);
              return true;
            } catch (Failure e) {
              return false;
            }
          };
      var x = pool.submit(action);
      var y = pool.submit(action);
      gate.countDown();
      assertNotEquals(x.get(30, TimeUnit.SECONDS), y.get(30, TimeUnit.SECONDS));
      assertEquals(1, store.active().size());
    }
  }

  @Test
  void concurrentAnyUsers() throws Exception {
    var users = List.of(user(), user(), user(), user());
    try (var pool = Executors.newFixedThreadPool(4)) {
      var tasks =
          users.stream()
              .<Callable<ReservationView>>map(u -> () -> create(u, RestroomPreference.ANY))
              .toList();
      for (var result : pool.invokeAll(tasks)) result.get();
      assertEquals(2, store.active().stream().filter(r -> r.status().equals("READY")).count());
      assertEquals(2, store.waiting().size());
    }
  }

  @Test
  void caseInsensitiveUsername() {
    String n = "name" + UUID.randomUUID().toString().replace("-", "");
    auth.register(new AuthApi.Register("T", "U", n, "password123", "password123", null));
    assertThrows(
        Failure.class,
        () ->
            auth.register(
                new AuthApi.Register(
                    "T", "U", n.toUpperCase(), "password123", "password123", null)));
  }

  @Test
  void refreshAndLogout() {
    String a = user();
    String name = db.queryForObject("select username from app_user where id=?", String.class, a);
    @SuppressWarnings("unchecked")
    var pair = (Map<String, Object>) auth.login(new AuthApi.Login(name, "password123"));
    String old = (String) pair.get("refreshToken");
    @SuppressWarnings("unchecked")
    var next = (Map<String, Object>) auth.refresh(old);
    assertThrows(Failure.class, () -> auth.refresh(old));
    auth.revoke(a);
    assertThrows(Failure.class, () -> auth.refresh((String) next.get("refreshToken")));
  }

  @Test
  void passwordAndDisabled() {
    String a = user();
    String name = db.queryForObject("select username from app_user where id=?", String.class, a);
    auth.change(a, new AuthApi.Change("password123", "newpassword123", "newpassword123"));
    assertThrows(Failure.class, () -> auth.login(new AuthApi.Login(name, "password123")));
    db.update("update app_user set enabled=0 where id=?", a);
    assertThrows(Failure.class, () -> auth.login(new AuthApi.Login(name, "newpassword123")));
  }

  @Test
  void databaseActiveIndexes() {
    String a = user();
    var r = create(a, RestroomPreference.IRANIAN);
    assertThrows(
        org.springframework.dao.DataIntegrityViolationException.class,
        () ->
            db.update(
                "insert into reservation(id,ticket_number,user_id,preference,status,queue_sequence,estimated_duration_minutes,created_at) values(?,?,?,'ANY','WAITING',99999,2,systimestamp)",
                UUID.randomUUID().toString(),
                "duplicate-user",
                a));
    String b = user();
    assertThrows(
        org.springframework.dao.DataIntegrityViolationException.class,
        () ->
            db.update(
                "insert into reservation(id,ticket_number,user_id,restroom_id,preference,status,queue_sequence,estimated_duration_minutes,created_at) values(?,?,?,1,'IRANIAN','READY',99999,2,systimestamp)",
                UUID.randomUUID().toString(),
                "duplicate-room",
                b));
  }

  @Test
  void concurrentRegistration() throws Exception {
    String name = "race" + UUID.randomUUID().toString().replace("-", "");
    try (var pool = Executors.newFixedThreadPool(2)) {
      Callable<Boolean> action =
          () -> {
            try {
              auth.register(
                  new AuthApi.Register("T", "U", name, "password123", "password123", null));
              return true;
            } catch (Failure e) {
              return false;
            }
          };
      var x = pool.submit(action);
      var y = pool.submit(action);
      assertNotEquals(x.get(30, TimeUnit.SECONDS), y.get(30, TimeUnit.SECONDS));
    }
  }

  @Test
  void extensionLimitAndInvalidDuration() {
    String a = user();
    assertThrows(Failure.class, () -> queue.create(a, RestroomPreference.ANY, 0));
    var r = queue.create(a, RestroomPreference.ANY, 30);
    queue.start(a, r.id());
    for (int i = 0; i < 6; i++) queue.extend(a, r.id(), "ext" + i);
    assertThrows(Failure.class, () -> queue.extend(a, r.id(), "over-limit"));
    assertEquals("IN_USE", store.get(r.id()).status());
  }

  @Test
  void maintenanceRejectsNewSpecific() {
    String actor = admin();
    queue.maintenance(actor, 1, RestroomStatus.OUT_OF_SERVICE);
    assertThrows(Failure.class, () -> create(user(), RestroomPreference.IRANIAN));
    queue.maintenance(actor, 2, RestroomStatus.CLEANING);
    assertThrows(Failure.class, () -> create(user(), RestroomPreference.ANY));
    queue.maintenance(actor, 1, RestroomStatus.AVAILABLE);
    assertEquals("READY", create(user(), RestroomPreference.ANY).status());
  }

  @Test
  void anyTiePreservesSpecificRoom() {
    String actor = admin();
    queue.maintenance(actor, 1, RestroomStatus.CLEANING);
    String a = user();
    var occupied = create(a, RestroomPreference.WESTERN);
    String b = user(), c = user();
    var any = create(b, RestroomPreference.ANY);
    var specific = create(c, RestroomPreference.WESTERN);
    queue.maintenance(actor, 1, RestroomStatus.AVAILABLE);
    assertEquals(1L, store.get(any.id()).restroomId());
    queue.cancel(a, occupied.id());
    assertEquals(2L, store.get(specific.id()).restroomId());
  }

  @Test
  void concurrentEntryAndScheduler() throws Exception {
    String a = user();
    var r = create(a, RestroomPreference.ANY);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var start = pool.submit(() -> queue.start(a, r.id()));
      var tick =
          pool.submit(
              () -> {
                queue.tick();
                return true;
              });
      start.get(30, TimeUnit.SECONDS);
      tick.get(30, TimeUnit.SECONDS);
      assertEquals("IN_USE", store.get(r.id()).status());
    }
  }

  @Test
  void concurrentRefreshIsSingleUse() throws Exception {
    String a = user();
    String name = db.queryForObject("select username from app_user where id=?", String.class, a);
    @SuppressWarnings("unchecked")
    var pair = (Map<String, Object>) auth.login(new AuthApi.Login(name, "password123"));
    String token = (String) pair.get("refreshToken");
    try (var pool = Executors.newFixedThreadPool(2)) {
      Callable<Boolean> action =
          () -> {
            try {
              auth.refresh(token);
              return true;
            } catch (Failure e) {
              return false;
            }
          };
      var x = pool.submit(action);
      var y = pool.submit(action);
      assertNotEquals(x.get(30, TimeUnit.SECONDS), y.get(30, TimeUnit.SECONDS));
    }
  }

  String userWithMobile() {
    String id = user();
    db.update("update app_user set mobile_number='09123456789' where id=?", id);
    return id;
  }

  @Test
  void readySmsSentOnceAfterCommit() {
    var r = create(userWithMobile(), RestroomPreference.ANY);
    assertEquals(
        "PENDING",
        db.queryForObject(
            "select status from sms_outbox where reservation_id=?", String.class, r.id()));
    sms.dispatch();
    sms.dispatch();
    assertEquals(1, smsCalls.get());
    assertEquals(
        "ACCEPTED",
        db.queryForObject(
            "select status from sms_outbox where reservation_id=?", String.class, r.id()));
  }

  @Test
  void smsRollsBackWithReservation() {
    String a = userWithMobile();
    assertThrows(
        IllegalStateException.class,
        () ->
            new org.springframework.transaction.support.TransactionTemplate(transactionManager)
                .execute(
                    status -> {
                      create(a, RestroomPreference.ANY);
                      throw new IllegalStateException("rollback");
                    }));
    assertEquals(0, db.queryForObject("select count(*) from sms_outbox", Integer.class));
    sms.dispatch();
    assertEquals(0, smsCalls.get());
  }

  @Test
  void expiredTurnDoesNotSendSms() {
    var r = create(userWithMobile(), RestroomPreference.ANY);
    db.update(
        "update reservation set expires_at=systimestamp-interval '1' minute where id=?", r.id());
    sms.dispatch();
    assertEquals(0, smsCalls.get());
    assertEquals(
        "EXPIRED",
        db.queryForObject(
            "select status from sms_outbox where reservation_id=?", String.class, r.id()));
  }

  @Test
  void missingMobileSkipsSms() {
    var r = create(user(), RestroomPreference.ANY);
    sms.dispatch();
    assertEquals(0, smsCalls.get());
    assertEquals(
        "SKIPPED",
        db.queryForObject(
            "select status from sms_outbox where reservation_id=?", String.class, r.id()));
  }

  @Test
  void enteredUserDoesNotReceiveStaleTurnSms() {
    String a = userWithMobile();
    var r = create(a, RestroomPreference.ANY);
    queue.start(a, r.id());
    sms.dispatch();
    assertEquals(0, smsCalls.get());
  }

  @Test
  void disabledUserDoesNotReceiveSms() {
    String a = userWithMobile();
    create(a, RestroomPreference.ANY);
    db.update("update app_user set enabled=0 where id=?", a);
    sms.dispatch();
    assertEquals(0, smsCalls.get());
  }

  @Test
  void registrationStoresOptionalMobile() {
    String name = "mobile" + UUID.randomUUID().toString().replace("-", "");
    @SuppressWarnings("unchecked")
    var result =
        (Map<String, Object>)
            auth.register(
                new AuthApi.Register(
                    "T", "U", name, "password123", "password123", null, "09123456789"));
    assertEquals("09123456789", result.get("MOBILE_NUMBER"));
    String id = user();
    assertNull(
        db.queryForObject("select mobile_number from app_user where id=?", String.class, id));
  }
}
