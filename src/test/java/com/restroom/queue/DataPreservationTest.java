package com.restroom.queue;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

class DataPreservationTest {
  // Production code, migrations and operation scripts must preserve stored data.
  // Isolated Testcontainers fixture resets live only under src/test.
  private static final Pattern DESTRUCTIVE =
      Pattern.compile(
          "(?i)\\bdelete\\s+from\\b|\\btruncate\\s+table\\b|\\bdrop\\s+(table|user)\\b"
              + "|\\.deleteAll(?:InBatch|ById)?\\s*\\("
              + "|\\bdown\\b[^\\r\\n]*(?:--volumes|\\s-v\\b)");

  @Test
  void productionSourcesAndDeploymentCannotDeleteStoredData() throws Exception {
    for (String root : new String[] {"src/main", "tools"}) {
      try (var files = Files.walk(Path.of(root))) {
        for (var path : files.filter(Files::isRegularFile).toList()) {
          String name = path.getFileName().toString();
          if (name.matches(".*\\.(java|sql|sh|ps1|yml|py)$") || name.endsWith("Jenkinsfile")) {
            assertFalse(
                DESTRUCTIVE.matcher(Files.readString(path)).find(),
                () -> "Destructive operation in " + path);
          }
        }
      }
    }
    String pipeline = Files.readString(Path.of("Jenkinsfile"));
    assertFalse(DESTRUCTIVE.matcher(pipeline).find());
    assertFalse(pipeline.contains("PRUNE_OTHER_USERS"));
    assertFalse(Files.exists(Path.of("tools/operations/prune-users.sql")));
    var configuration =
        new YamlPropertySourceLoader()
            .load("application", new ClassPathResource("application.yml"));
    assertEquals(true, configuration.getFirst().getProperty("spring.flyway.clean-disabled"));
  }
}
