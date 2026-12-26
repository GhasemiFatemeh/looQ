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
                .version("1.1.0")
                .description(
                    "Organization and floor scoped FIFO queues. Authenticate with login, use Bearer access tokens, and subscribe to fetch-based SSE. All timestamps are UTC. Never send tokens in URLs."))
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

  private Schema<?> profile() {
    var profile = new ObjectSchema();
    for (String name :
        List.of(
            "ID",
            "FIRST_NAME",
            "LAST_NAME",
            "USERNAME",
            "ROLE",
            "EMAIL",
            "MOBILE_NUMBER",
            "organizationName",
            "teamName",
            "floorName",
            "membershipStatus",
            "membershipReason",
            "onboardingStatus",
            "platformRole",
            "avatarSvg")) profile.addProperty(name, new StringSchema());
    for (String name :
        List.of("organizationId", "floorId", "teamId", "floorNumber", "unitNumber", "ENABLED"))
      profile.addProperty(name, new IntegerSchema().format("int64"));
    for (String name : List.of("floorAdminFloorIds", "managedTeamIds"))
      profile.addProperty(name, new ArraySchema().items(new IntegerSchema().format("int64")));
    return profile;
  }

  @Bean
  OpenApiCustomizer examples() {
    return api -> {
      api.getComponents().addSchemas("UserProfile", profile());
      api.getPaths()
          .forEach(
              (path, item) -> {
                if (Set.of(
                            "/api/v1/auth/me",
                            "/api/v1/auth/register",
                            "/api/v1/auth/me/avatar",
                            "/api/v1/admin/users",
                            "/api/v1/admin/users/{id}",
                            "/api/v1/admin/users/{id}/disable")
                        .contains(path)
                    || path.endsWith("/mobile-number")) {
                  item.readOperationsMap()
                      .forEach(
                          (method, op) -> {
                            if (method == PathItem.HttpMethod.GET
                                && !path.equals("/api/v1/auth/me")) return;
                            String status = method == PathItem.HttpMethod.POST ? "201" : "200";
                            op.getResponses()
                                .addApiResponse(
                                    status,
                                    new ApiResponse()
                                        .description("Updated user profile")
                                        .content(
                                            new Content()
                                                .addMediaType(
                                                    "application/json",
                                                    new MediaType()
                                                        .schema(
                                                            new Schema<>()
                                                                .$ref(
                                                                    "#/components/schemas/UserProfile")))));
                          });
                }
                if (path.endsWith("/avatar") && item.getPut() != null)
                  item.getPut()
                      .getResponses()
                      .addApiResponse("400", new ApiResponse().description("INVALID_AVATAR"));
              });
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
