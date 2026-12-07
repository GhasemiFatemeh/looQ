package com.restroom.queue;

import io.swagger.v3.oas.models.*;
import io.swagger.v3.oas.models.media.*;
import io.swagger.v3.oas.models.responses.*;
import io.swagger.v3.oas.models.security.*;
import java.util.*;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.*;

@Configuration
public class OpenApi {
  @Bean
  public OpenAPI api() {
    return new OpenAPI()
        .info(
            new io.swagger.v3.oas.models.info.Info()
                .title("Restroom Queue API")
                .version("1.0.2")
                .description(
                    "Two-restroom FIFO queue. Authenticate with login, use Bearer access tokens, and subscribe to fetch-based SSE. All timestamps are UTC. Never send tokens in URLs."))
        .components(
            new Components()
                .addSecuritySchemes(
                    "bearerAuth",
                    new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")))
        .addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
  }

  @Bean
  OpenApiCustomizer examples() {
    return api -> {
      api.getPaths()
          .forEach(
              (path, item) ->
                  item.readOperations()
                      .forEach(
                          operation -> {
                            if (operation.getSummary() == null)
                              operation.setSummary(
                                  path.substring(path.lastIndexOf('/') + 1).replace('-', ' '));
                            var error =
                                new ApiResponse()
                                    .description(
                                        "Business error or validation failure; code identifies the business rule")
                                    .content(
                                        new Content()
                                            .addMediaType(
                                                "application/problem+json",
                                                new MediaType()
                                                    .example(
                                                        Map.of(
                                                            "type",
                                                            "about:blank",
                                                            "title",
                                                            "Conflict",
                                                            "status",
                                                            409,
                                                            "detail",
                                                            "INVALID_RESERVATION_STATE",
                                                            "code",
                                                            "INVALID_RESERVATION_STATE"))));
                            operation.getResponses().addApiResponse("409", error);
                            if (path.startsWith("/api/v1/auth/")
                                && (path.endsWith("/login")
                                    || path.endsWith("/register")
                                    || path.endsWith("/refresh"))) operation.setSecurity(List.of());
                          }));
    };
  }
}
