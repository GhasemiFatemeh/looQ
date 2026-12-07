package com.restroom.queue;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.*;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Run against a dedicated migrated test schema only. */
@EnabledIfEnvironmentVariable(named = "ORACLE_TEST_URL", matches = ".+")
class OracleIntegrationTest {
  Connection connection() throws SQLException {
    return DriverManager.getConnection(
        System.getenv("ORACLE_TEST_URL"),
        System.getenv("ORACLE_TEST_USERNAME"),
        System.getenv("ORACLE_TEST_PASSWORD"));
  }

  @Test
  void databaseRejectsCaseInsensitiveDuplicates() throws Exception {
    String name = "it_" + UUID.randomUUID().toString().replace("-", "");
    try (var c = connection()) {
      c.setAutoCommit(false);
      try (var p =
          c.prepareStatement(
              "insert into app_user(id,first_name,last_name,username,password_hash) values(?,?,?,?,?)")) {
        p.setString(1, UUID.randomUUID().toString());
        p.setString(2, "Integration");
        p.setString(3, "Test");
        p.setString(4, name);
        p.setString(5, "test-only");
        p.executeUpdate();
        p.setString(1, UUID.randomUUID().toString());
        p.setString(4, name.toUpperCase());
        assertThrows(SQLException.class, p::executeUpdate);
      } finally {
        c.rollback();
      }
    }
  }
}
