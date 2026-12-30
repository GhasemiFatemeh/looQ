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
@EnabledIfEnvironmentVariable(named = "RUN_POSTGRES_TESTS", matches = "true")
class QueuePostgresTest {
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
    if ("true".equals(System.getenv("LOOQ_DISPOSABLE_PG"))) {
      String schema = "test_" + UUID.randomUUID().toString().replace("-", "");
      r.add(
          "spring.datasource.url",
          () -> "jdbc:postgresql://127.0.0.1:55439/postgres?currentSchema=" + schema);
      r.add("spring.flyway.schemas", () -> schema);
    } else {
      oracle =
          new GenericContainer<>("postgres:17-alpine")
              .withEnv("POSTGRES_PASSWORD", password)
              .withEnv("POSTGRES_USER", "QUEUE_TEST")
              .withEnv("POSTGRES_DB", "queue_test")
              .withExposedPorts(5432)
              .waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(10)));
      oracle.start();
      r.add(
          "spring.datasource.url",
          () ->
              "jdbc:postgresql://"
                  + oracle.getHost()
                  + ":"
                  + oracle.getMappedPort(5432)
                  + "/queue_test");
    }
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
    db.update("delete from feedback");
    db.update("delete from ticket");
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
    db.update(
        "insert into membership(user_id,organization_id,status) values(?,1,'ACTIVE')", r.get("ID"));
    return (String) r.get("ID");
  }

  String admin() {
    String id = user();
    db.update("update app_user set role='ADMIN',platform_role='SUPER_ADMIN' where id=?", id);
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
        "update reservation set estimated_end_at=current_timestamp-interval '2 minute' where id=?",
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
        "update reservation set expires_at=current_timestamp-interval '1 minute' where id=?",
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
                "insert into reservation(id,ticket_number,user_id,preference,status,queue_sequence,estimated_duration_minutes,created_at) values(?,?,?,'ANY','WAITING',99999,2,current_timestamp)",
                UUID.randomUUID().toString(),
                "duplicate-user",
                a));
    String b = user();
    assertThrows(
        org.springframework.dao.DataIntegrityViolationException.class,
        () ->
            db.update(
                "insert into reservation(id,ticket_number,user_id,restroom_id,preference,status,queue_sequence,estimated_duration_minutes,created_at) values(?,?,?,1,'IRANIAN','READY',99999,2,current_timestamp)",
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
        "update reservation set expires_at=current_timestamp-interval '1 minute' where id=?",
        r.id());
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

  @Autowired OrganizationApi orgs;
  @Autowired ListsApi lists;
  @Autowired RestroomApi rooms;
  @Autowired AvatarApi avatars;
  @Autowired MobileApi mobile;
  @Autowired UserAdminService accounts;
  @Autowired com.restroom.queue.notification.EventApi events;

  org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken actor(
      String id) {
    var jwt =
        org.springframework.security.oauth2.jwt.Jwt.withTokenValue("fixture")
            .header("alg", "none")
            .subject(id)
            .expiresAt(Instant.now().plusSeconds(120))
            .claim("ver", 0)
            .build();
    return new org.springframework.security.oauth2.server.resource.authentication
        .JwtAuthenticationToken(jwt);
  }

  String pending(Long team) {
    var result =
        (Map<?, ?>)
            auth.register(
                new AuthApi.Register(
                    "New",
                    "Member",
                    "new" + UUID.randomUUID(),
                    "password123",
                    "password123",
                    null,
                    null,
                    1L,
                    team,
                    null));
    return (String) result.get("ID");
  }

  @Test
  void membershipAndAssignments() {
    var root = actor(admin());
    var floor = actor(user());
    var manager = actor(user());
    assertTrue(orgs.admins(root, 1, 1).isEmpty());
    assertEquals(
        1, orgs.replace(root, 1, 1, new OrganizationApi.Admins(List.of(floor.getName()))).size());
    assertThrows(
        Failure.class,
        () -> orgs.replace(root, 1, 1, new OrganizationApi.Admins(List.of("missing"))));
    assertEquals(1, orgs.admins(root, 1, 1).size());
    var team = (Map<?, ?>) orgs.createTeam(manager, 1, new OrganizationApi.Team("A", 1L, 20));
    long id = (Long) team.get("id");
    var profile = (Map<?, ?>) auth.me(manager.getName());
    assertNull(profile.get("teamId"));
    assertEquals(List.of(id), profile.get("managedTeamIds"));
    String p = pending(id), without = pending(null);
    assertThrows(Failure.class, () -> queue.create(p, RestroomPreference.ANY, 2));
    assertEquals(2, lists.members(root, 1, null, null, "PENDING", 0, 1).total());
    assertEquals(1, lists.members(floor, 1, null, null, "PENDING", 0, 1).total());
    assertThrows(Failure.class, () -> orgs.decide(floor, 1, without, "approve", null));
    orgs.decide(root, 1, without, "approve", null);
    orgs.decide(manager, 1, p, "approve", null);
    assertThrows(Failure.class, () -> orgs.decide(manager, 1, p, "approve", null));
    assertTrue(orgs.replace(root, 1, 1, new OrganizationApi.Admins(List.of())).isEmpty());
    assertThrows(
        Failure.class, () -> queue.maintenance(floor.getName(), 1, RestroomStatus.CLEANING));
    var first = queue.create(p, RestroomPreference.ANY, 2, 1L, 1L);
    queue.start(p, first.id());
    assertEquals(1, lists.reservations(manager, 1L, id, "IN_USE", 0, 1).total());
    queue.forceComplete(manager.getName(), first.id(), true, "Verified empty");
  }

  @Test
  void qrFeedbackAvatarAndCheckout() throws Exception {
    var root = actor(admin());
    var owner = actor(user());
    var next = actor(user());
    var floor = actor(user());
    orgs.replace(root, 1, 1, new OrganizationApi.Admins(List.of(floor.getName())));
    var first = queue.create(owner.getName(), RestroomPreference.ANY, 2, 1L, 1L);
    queue.start(owner.getName(), first.id());
    var second = queue.create(next.getName(), RestroomPreference.ANY, 2, 1L, 1L);
    assertEquals("WAITING", second.status());
    assertEquals(1L, second.requestedRestroomId());
    assertEquals(
        2, rooms.nearest(next, null, null, RestroomPreference.ANY).getFirst().restroomId());
    String svg = "<svg xmlns='http://www.w3.org/2000/svg'><circle r='5'/></svg>";
    avatars.save(next, new AvatarApi.Avatar(svg, false));
    assertNull(dashboard.dashboard(owner.getName()).queueEntries().getFirst().avatarSvg());
    avatars.save(next, new AvatarApi.Avatar(svg, true));
    var view = dashboard.dashboard(owner.getName());
    assertEquals(svg, view.queueEntries().getFirst().avatarSvg());
    var mapper = new tools.jackson.databind.ObjectMapper();
    assertFalse(mapper.writeValueAsString(view.restrooms()).contains("avatarSvg"));
    var initial =
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(events)
            .build()
            .perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                        "/api/v1/events")
                    .param("floorId", "1")
                    .principal(owner))
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertEquals(1, initial.split("avatarSvg", -1).length - 1);
    assertTrue(initial.contains("circle"));
    assertFalse(mapper.writeValueAsString(view.queueEntries()).contains("userId"));
    db.update("update app_user set first_name=' ' where id=?", next.getName());
    assertNull(dashboard.dashboard(owner.getName()).queueEntries().getFirst().avatarSvg());
    db.update("update app_user set first_name='Next' where id=?", next.getName());
    avatars.delete(next);
    assertNull(dashboard.dashboard(owner.getName()).queueEntries().getFirst().avatarSvg());
    assertThrows(
        Failure.class, () -> queue.forceComplete(next.getName(), first.id(), true, "checked"));
    try (var pool = Executors.newFixedThreadPool(2)) {
      Callable<Boolean> action =
          () -> {
            try {
              queue.forceComplete(floor.getName(), first.id(), true, "checked");
              return true;
            } catch (Failure e) {
              return false;
            }
          };
      var one = pool.submit(action);
      var two = pool.submit(action);
      assertNotEquals(one.get(), two.get());
    }
    assertEquals("READY", store.get(second.id()).status());
    var feedback = new ListsApi.Feedback(4, List.of("CLEANING"), "ok");
    assertThrows(Failure.class, () -> lists.submit(next, first.id(), feedback));
    lists.submit(owner, first.id(), feedback);
    assertThrows(Failure.class, () -> lists.submit(owner, first.id(), feedback));
    assertEquals(1, lists.feedback(floor, 1L, 0, 1).total());
    assertFalse(lists.feedback(floor, 1L, 0, 1).items().getFirst().containsKey("userId"));
  }

  @Test
  void sseAndTenantIsolation() throws Exception {
    var root = actor(admin());
    var member = actor(user());
    long otherOrg =
        (Long)
            ((Map<?, ?>) orgs.create(root, new OrganizationApi.Organization("Other", "OTHER")))
                .get("id");
    long foreign =
        (Long)
            ((Map<?, ?>) orgs.createFloor(root, otherOrg, new OrganizationApi.Floor("Other", 2)))
                .get("id");
    assertThrows(Failure.class, () -> events.events(member, foreign));
    long here =
        (Long)
            ((Map<?, ?>) orgs.createFloor(root, 1, new OrganizationApi.Floor("Next", 22)))
                .get("id");
    var room =
        (Map<?, ?>)
            rooms.create(
                root,
                1,
                new RestroomApi.Room(
                    here, null, "Shared", 8, "left", RestroomType.WESTERN, true, true));
    long roomId = (Long) room.get("restroomId");
    assertEquals(here, rooms.get(member, 1, roomId).get("floorId"));
    assertThrows(
        Failure.class, () -> queue.create(member.getName(), RestroomPreference.ANY, 2, 1L, roomId));
    var mvc =
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(events).build();
    var main =
        mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                        "/api/v1/events")
                    .principal(member))
            .andReturn()
            .getResponse();
    var sub =
        mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                        "/api/v1/events")
                    .param("floorId", Long.toString(here))
                    .principal(member))
            .andReturn()
            .getResponse();
    assertTrue(sub.getContentAsString().contains("DASHBOARD_UPDATED"));
    queue.create(member.getName(), RestroomPreference.ANY, 2, here, roomId);
    assertTrue(main.getContentAsString().contains("RESERVATION_READY"));
    assertTrue(sub.getContentAsString().contains("resyncRequired"));
    assertFalse(sub.getContentAsString().contains("RESERVATION_READY"));
    db.update("update restroom set enabled=false where id=?", roomId);
  }

  @Test
  void platformAndMobile() {
    var root = actor(admin());
    String legacy = user();
    db.update("update app_user set role='ADMIN' where id=?", legacy);
    assertThrows(
        Failure.class,
        () -> mobile.admin(actor(legacy), root.getName(), new MobileApi.Mobile(null)));
    var profile =
        (Map<?, ?>)
            accounts.create(
                root.getName(),
                new AdminApi.Create(
                    "A", "B", "adminnew", "password123", null, AdminApi.Role.ADMIN, true));
    assertEquals("SUPER_ADMIN", profile.get("platformRole"));
    assertEquals(
        "09123456789",
        ((Map<?, ?>) mobile.admin(root, legacy, new MobileApi.Mobile("09123456789")))
            .get("MOBILE_NUMBER"));
  }

  @Test
  @org.springframework.transaction.annotation.Transactional
  void dedicatedAccess() {
    var root = actor(admin());
    var manager = actor(user());
    var outsider = actor(user());
    long team =
        (Long)
            ((Map<?, ?>) orgs.createTeam(manager, 1, new OrganizationApi.Team("Private", 1L, 55)))
                .get("id");
    String member = pending(team);
    orgs.decide(manager, 1, member, "approve", null);
    long id =
        (Long)
            ((Map<?, ?>)
                    rooms.create(
                        root,
                        1,
                        new RestroomApi.Room(
                            1L, team, "Dedicated", 55, "near", RestroomType.WESTERN, true, true)))
                .get("restroomId");
    assertEquals(
        id,
        rooms.nearest(actor(member), null, null, RestroomPreference.ANY).getFirst().restroomId());
    assertFalse(
        rooms.nearest(outsider, null, null, RestroomPreference.ANY).stream()
            .anyMatch(r -> r.restroomId() == id));
    assertThrows(Failure.class, () -> rooms.get(outsider, 1, id));
    assertThrows(
        Failure.class, () -> queue.create(outsider.getName(), RestroomPreference.ANY, 2, 1L, id));
    queue.create(member, RestroomPreference.ANY, 2, 1L, id);
    assertFalse(
        dashboard.dashboard(outsider.getName()).restrooms().stream()
            .anyMatch(r -> r.restroomId() == id));
  }

  @Test
  void migrateExistingRecords() {
    String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
    var source = db.getDataSource();
    org.flywaydb.core.Flyway.configure()
        .dataSource(source)
        .schemas(schema)
        .locations("classpath:db/postgresql")
        .target("4")
        .load()
        .migrate();
    db.update(
        "insert into "
            + schema
            + ".app_user(id,first_name,last_name,username,password_hash,role) values('old','A','B','legacy','fixture','ADMIN')");
    db.update(
        "insert into "
            + schema
            + ".reservation(id,ticket_number,user_id,preference,status,queue_sequence,estimated_duration_minutes,created_at) values('r','RQ-0','old','ANY','WAITING',1,5,now())");
    db.execute("alter table " + schema + ".app_user add avatar_svg text default '<svg/>'");
    org.flywaydb.core.Flyway.configure()
        .dataSource(source)
        .schemas(schema)
        .locations("classpath:db/postgresql")
        .load()
        .migrate();
    assertEquals(
        1,
        db.queryForObject(
            "select count(*) from "
                + schema
                + ".app_user u join "
                + schema
                + ".floor_admin a on a.user_id=u.id join "
                + schema
                + ".reservation r on r.user_id=u.id and r.floor_id=a.floor_id where u.platform_role='USER' and u.avatar_svg='<svg/>' and not u.avatar_public and r.status='WAITING'",
            Integer.class));
  }

  @Test
  void ticketApproval() {
    var root = actor(admin());
    var applicant = actor(pending(null));
    long id =
        (Long)
            ((Map<?, ?>)
                    orgs.ticket(
                        applicant, new OrganizationApi.Organization("Test office", "OFFICE")))
                .get("id");
    assertEquals(
        applicant.getName(),
        lists.tickets(root, "PENDING", 0, 1).items().getFirst().get("requesterUserId"));
    assertThrows(Failure.class, () -> orgs.resolve(applicant, id, "approve", null));
    orgs.resolve(root, id, "approve", null);
    assertNotNull(orgs.mine(applicant).getFirst().get("organizationId"));
    assertEquals("ACTIVE", ((Map<?, ?>) auth.me(applicant.getName())).get("membershipStatus"));
  }

  @Autowired org.springframework.web.context.WebApplicationContext context;

  @Test
  void httpContracts() throws Exception {
    var mvc =
        org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(context)
            .build();
    var api =
        mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                    "/v3/api-docs"))
            .andReturn()
            .getResponse();
    assertEquals(200, api.getStatus());
    java.nio.file.Files.write(
        java.nio.file.Path.of("target", "looq-openapi.json"), api.getContentAsByteArray());
    assertTrue(api.getContentAsString().contains("UserProfile"));
    assertTrue(
        api.getContentAsString().contains("/api/v1/organizations/{orgId}/floors/{floorId}/admins"));
    var member = actor(user());
    var fail =
        mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
                        "/api/v1/auth/me/avatar")
                    .principal(member)
                    .contentType("application/json")
                    .content("{\"avatarSvg\":\"<svg onload='x'/>\"}"))
            .andReturn()
            .getResponse();
    assertEquals(400, fail.getStatus());
    assertTrue(fail.getContentAsString().contains("INVALID_AVATAR"), fail.getContentAsString());
    var saved =
        mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
                        "/api/v1/auth/me/avatar")
                    .principal(member)
                    .contentType("application/json")
                    .content("{\"avatarSvg\":\"<svg/>\"}"))
            .andReturn()
            .getResponse();
    assertEquals(200, saved.getStatus());
    assertFalse(
        db.queryForObject(
            "select avatar_public from app_user where id=?", Boolean.class, member.getName()));
    for (String mobile : List.of("", "۰۹۱۲۳۴۵۶۷۸۹", "0912345678x")) {
      var invalid =
          mvc.perform(
                  org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
                          "/api/v1/auth/me/mobile-number")
                      .principal(member)
                      .contentType("application/json")
                      .content("{\"mobileNumber\":\"" + mobile + "\"}"))
              .andReturn()
              .getResponse();
      assertEquals(400, invalid.getStatus());
    }
    var ok =
        mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
                        "/api/v1/auth/me/mobile-number")
                    .principal(member)
                    .contentType("application/json")
                    .content("{\"mobileNumber\":null}"))
            .andReturn()
            .getResponse();
    assertEquals(200, ok.getStatus());
    assertTrue(ok.getContentAsString().contains("MOBILE_NUMBER"));
  }

  @Test
  void ownerReadsOnlyOwnTicketAndFeedback() {
    var root = actor(admin());
    var owner = actor(user());
    var other = actor(user());
    long ticket =
        (Long)
            ((Map<?, ?>) orgs.ticket(owner, new OrganizationApi.Organization("North", "NTEST")))
                .get("id");
    orgs.resolve(root, ticket, "reject", new OrganizationApi.Decision("Duplicate"));
    assertTrue(orgs.mine(other).isEmpty());
    var row = orgs.mine(owner).getFirst();
    assertEquals("Duplicate", row.get("reason"));
    assertNotNull(row.get("resolvedAt"));
    assertNull(row.get("organizationId"));
    var r = queue.create(owner.getName(), RestroomPreference.ANY, 3);
    queue.start(owner.getName(), r.id());
    assertEquals(
        "RESTROOM_IN_USE",
        assertThrows(
                Failure.class,
                () -> orgs.editFloor(root, 1, 1, new OrganizationApi.FloorPatch(null, null, false)))
            .getMessage());
    queue.complete(owner.getName(), r.id());
    assertEquals(404, assertThrows(Failure.class, () -> lists.ownFeedback(owner, r.id())).status);
    lists.submit(owner, r.id(), new ListsApi.Feedback(5, List.of("OTHER"), "Good"));
    var value = lists.ownFeedback(owner, r.id());
    assertEquals(5, value.get("rating"));
    assertNotNull(value.get("createdAt"));
    assertEquals(404, assertThrows(Failure.class, () -> lists.ownFeedback(other, r.id())).status);
  }

  @Test
  void scopeAndDirectoryChanges() {
    var root = actor(admin());
    var manager = actor(user());
    var outsider = actor(user());
    long team =
        (Long)
            ((Map<?, ?>) orgs.createTeam(manager, 1, new OrganizationApi.Team("North", 1L, 210)))
                .get("id");
    orgs.createTeam(manager, 1, new OrganizationApi.Team("South", 1L, 211));
    var patch = new OrganizationApi.TeamPatch("Renamed", 212, false);
    assertEquals(
        403, assertThrows(Failure.class, () -> orgs.editTeam(outsider, 1, team, patch)).status);
    assertEquals(
        "DUPLICATE_UNIT_NUMBER",
        assertThrows(
                Failure.class,
                () ->
                    orgs.editTeam(manager, 1, team, new OrganizationApi.TeamPatch(null, 211, null)))
            .getMessage());
    assertEquals(false, orgs.editTeam(manager, 1, team, patch).get("enabled"));
    assertEquals(212, orgs.team(manager, 1, team).get("unitNumber"));
    assertEquals(manager.getName(), orgs.team(manager, 1, team).get("managerUserId"));
    assertThrows(Failure.class, () -> pending(team));
    assertThrows(
        Failure.class,
        () -> orgs.editFloor(manager, 1, 1, new OrganizationApi.FloorPatch(null, null, false)));
    var page = (ListsApi.Page) accounts.list(root.getName(), 0, 100);
    var row =
        page.items().stream()
            .filter(x -> x.get("ID").equals(manager.getName()))
            .findFirst()
            .orElseThrow();
    assertEquals("ACTIVE", row.get("membershipStatus"));
    assertEquals("Legacy", row.get("organizationName"));
    assertEquals(1, row.get("ENABLED"));
    assertTrue(Arrays.asList((Object[]) row.get("managedTeamIds")).contains(team));
  }

  @Test
  void disabledFloorAndOrganization() throws Exception {
    var root = actor(admin());
    var member = actor(user());
    long f =
        (Long)
            ((Map<?, ?>) orgs.createFloor(root, 1, new OrganizationApi.Floor("Test", 44)))
                .get("id");
    var room =
        (Map<?, ?>)
            rooms.create(
                root,
                1,
                new RestroomApi.Room(f, null, "Test", 10, null, RestroomType.WESTERN, true, true));
    assertEquals(
        "DUPLICATE_FLOOR_NUMBER",
        assertThrows(
                Failure.class,
                () -> orgs.editFloor(root, 1, f, new OrganizationApi.FloorPatch(null, 1, null)))
            .getMessage());
    orgs.editFloor(root, 1, f, new OrganizationApi.FloorPatch(null, null, false));
    assertThrows(
        Failure.class,
        () ->
            queue.create(
                member.getName(), RestroomPreference.ANY, 3, f, (Long) room.get("restroomId")));
    assertTrue(
        rooms.nearest(member, null, null, RestroomPreference.ANY).stream()
            .noneMatch(r -> r.floorId() == f));
    assertThrows(Failure.class, () -> events.events(member, f));
    long org =
        (Long)
            ((Map<?, ?>)
                    orgs.create(
                        root, new OrganizationApi.Organization("SearchTest", "SEARCH_TEST")))
                .get("id");
    var patch = new OrganizationApi.OrganizationPatch();
    patch.setDescription("Description");
    orgs.editOrg(root, org, patch);
    var rename = new OrganizationApi.OrganizationPatch();
    rename.name = "Renamed";
    assertEquals("Description", orgs.editOrg(root, org, rename).get("description"));
    rename.setDescription(null);
    rename.enabled = false;
    assertNull(orgs.editOrg(root, org, rename).get("description"));
    assertTrue(orgs.organizations(member, "SEARCH_TEST").isEmpty());
    assertEquals(1, orgs.organizations(root, "SEARCH_TEST").size());
    assertThrows(
        Failure.class, () -> orgs.join(actor(pending(null)), org, new OrganizationApi.Join(null)));
  }

  @Test
  void groupedAndLegacyNearest() throws Exception {
    var mvc =
        org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(context)
            .build();
    var member = actor(user());
    queue.create(member.getName(), RestroomPreference.ANY, 2, 1L, 1L);
    var mapper = new tools.jackson.databind.ObjectMapper();
    for (boolean grouped : List.of(true, false)) {
      var resp =
          mvc.perform(
                  org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                          "/api/v1/restrooms/nearest")
                      .param("grouped", String.valueOf(grouped))
                      .param("floorId", "1")
                      .principal(member))
              .andReturn()
              .getResponse();
      assertEquals(200, resp.getStatus(), resp.getContentAsString());
      var json = mapper.readTree(resp.getContentAsString());
      if (grouped) {
        assertEquals(1, json.get("sourceFloorId").asInt());
        assertTrue(json.get("available").get(0).get("sameFloor").asBoolean());
        assertEquals(1, json.get("alternatives").get(0).get("restroomId").asInt());
      } else assertTrue(json.isArray());
    }
  }

  @Test
  void directoryHttpAndRootWithoutMembership() throws Exception {
    var mvc =
        org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(context)
            .build();
    var root = actor(admin());
    var profile =
        (Map<?, ?>)
            accounts.create(
                root.getName(),
                new AdminApi.Create(
                    "Global", "User", "rootSync", "password123", null, AdminApi.Role.ADMIN, true));
    var global = actor((String) profile.get("ID"));
    assertNull(profile.get("organizationId"));
    assertEquals(1, dashboard.dashboard(global.getName(), 1L).floorId());
    assertNotNull(events.events(global, 1L));
    assertFalse(rooms.nearest(global, 1L, null, RestroomPreference.ANY).isEmpty());
    long id =
        (Long)
            ((Map<?, ?>)
                    orgs.create(global, new OrganizationApi.Organization("No floors", "NOFLOORS")))
                .get("id");
    orgs.join(global, id, new OrganizationApi.Join(null));
    assertEquals("PENDING", ((Map<?, ?>) auth.me(global.getName())).get("membershipStatus"));
    for (String value : List.of("\"New description\"", "null")) {
      var response =
          mvc.perform(
                  org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(
                          "/api/v1/admin/organizations/" + id)
                      .principal(global)
                      .contentType("application/json")
                      .content("{\"description\":" + value + "}"))
              .andReturn()
              .getResponse();
      assertEquals(200, response.getStatus(), response.getContentAsString());
      assertTrue(response.getContentAsString().contains("\"description\":" + value));
    }
    var member = actor(user());
    long team =
        (Long)
            ((Map<?, ?>) orgs.createTeam(member, 1, new OrganizationApi.Team("Directory", 1L, 379)))
                .get("id");
    var resp =
        mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                        "/api/v1/organizations/1/teams")
                    .principal(member))
            .andReturn()
            .getResponse();
    assertEquals(200, resp.getStatus());
    assertTrue(resp.getContentAsString().contains(member.getName()));
    var patch =
        mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(
                        "/api/v1/organizations/1/teams/" + team)
                    .principal(member)
                    .contentType("application/json")
                    .content("{\"unitNumber\":380}"))
            .andReturn()
            .getResponse();
    assertEquals(200, patch.getStatus());
    assertTrue(patch.getContentAsString().contains("\"unitNumber\":380"));
    var absent =
        mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                        "/api/v1/reservations/missing/feedback")
                    .principal(member))
            .andReturn()
            .getResponse();
    assertEquals(404, absent.getStatus());
    assertTrue(absent.getContentAsString().contains("FEEDBACK_NOT_FOUND"));
  }
}
