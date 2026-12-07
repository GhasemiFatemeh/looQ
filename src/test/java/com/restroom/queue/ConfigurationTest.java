package com.restroom.queue;

import static org.junit.jupiter.api.Assertions.*;

import com.restroom.queue.reservation.QueueProperties;
import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

class ConfigurationTest {
  @ParameterizedTest
  @ValueSource(strings = {"default", "local", "prod"})
  void profilesPreserveSharedDefaults(String profile) throws IOException {
    var environment = new MockEnvironment();
    var loader = new YamlPropertySourceLoader();
    for (String file : new String[] {"application-" + profile + ".yml", "application.yml"}) {
      for (var source : loader.load(file, new ClassPathResource(file))) {
        environment.getPropertySources().addLast(source);
      }
    }
    environment.setProperty("JWT_SECRET", "test-only-signing-key");
    environment.setProperty("ORACLE_URL", "jdbc:oracle:thin:@//localhost:1521/FREEPDB1");
    environment.setProperty("ORACLE_USERNAME", "test-user");
    environment.setProperty("ORACLE_PASSWORD", "test-password");

    var binder = Binder.get(environment);
    var auth = binder.bind("app.auth", AuthProperties.class).get();
    var queue = binder.bind("app.queue", QueueProperties.class).get();

    assertTrue(auth.registrationEnabled());
    assertEquals(Duration.ofMinutes(15), auth.accessTokenExpiration());
    assertEquals(Duration.ofHours(8), auth.adminAccessTokenExpiration());
    assertEquals(Duration.ofDays(7), auth.refreshTokenExpiration());
    assertEquals(8, auth.minimumPasswordLength());
    assertEquals(1, queue.minimumDurationMinutes());
    assertEquals(30, queue.maximumDurationMinutes());
    assertEquals(5, queue.extensionMinutes());
    assertEquals(60, queue.maximumTotalMinutes());
    assertEquals(Duration.ofSeconds(120), queue.entryGracePeriod());
    assertEquals(Duration.ofMinutes(1), queue.reminderBeforeEnd());
    assertEquals("5s", environment.getProperty("app.queue.scheduler-interval"));
    assertEquals("15s", environment.getProperty("app.sse.heartbeat-interval"));
    assertEquals("false", environment.getProperty("app.sms.enabled"));
    assertEquals("true", environment.getProperty("spring.flyway.clean-disabled"));
    assertEquals("validate", environment.getProperty("spring.jpa.hibernate.ddl-auto"));
    assertEquals("never", environment.getProperty("management.endpoint.health.show-details"));
    assertEquals(
        "jdbc:oracle:thin:@//localhost:1521/FREEPDB1",
        environment.getProperty("spring.datasource.url"));
  }
}
