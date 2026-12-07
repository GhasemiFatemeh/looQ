package com.restroom.queue.config;

import com.restroom.queue.UserAdminService;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

@Configuration
public class AdminBootstrap {
  @Bean
  ApplicationRunner bootstrap(UserAdminService users, Environment env) {
    return args -> {
      String username = env.getProperty("APP_BOOTSTRAP_ADMIN_USERNAME"),
          password = env.getProperty("APP_BOOTSTRAP_ADMIN_PASSWORD");
      if (username != null && password != null) users.bootstrap(username, password);
    };
  }
}
