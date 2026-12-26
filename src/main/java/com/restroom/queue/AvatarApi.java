package com.restroom.queue;

import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.w3c.dom.*;

@RestController
@Transactional
@RequestMapping("/api/v1")
public class AvatarApi {
  private final JdbcTemplate db;
  private final AuthService auth;
  private final com.restroom.queue.notification.EventHub events;

  public AvatarApi(
      JdbcTemplate db, AuthService auth, com.restroom.queue.notification.EventHub events) {
    this.db = db;
    this.auth = auth;
    this.events = events;
  }

  public record Avatar(String avatarSvg, Boolean queueVisibilityConfirmed) {}

  @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
  org.springframework.http.ProblemDetail malformed() {
    var detail =
        org.springframework.http.ProblemDetail.forStatusAndDetail(
            org.springframework.http.HttpStatus.BAD_REQUEST, "INVALID_AVATAR");
    detail.setProperty("code", "INVALID_AVATAR");
    return detail;
  }

  @GetMapping("/auth/me/avatar")
  public Object avatar(Authentication a) {
    return db.queryForMap(
        "select avatar_svg as \"avatarSvg\" from app_user where id=?", a.getName());
  }

  @io.swagger.v3.oas.annotations.Operation(
      summary = "Save avatar. Confirm to make it visible beside your first name in floor queues.")
  @PutMapping("/auth/me/avatar")
  public Object save(Authentication a, @RequestBody Avatar body) {
    validate(body.avatarSvg());
    return write(
        a.getName(), body.avatarSvg(), Boolean.TRUE.equals(body.queueVisibilityConfirmed()));
  }

  @DeleteMapping("/auth/me/avatar")
  public Object delete(Authentication a) {
    return write(a.getName(), null, false);
  }

  private Object write(String user, String svg, boolean visible) {
    db.update(
        "update app_user set avatar_svg=?,avatar_public=?,updated_at=now() where id=?",
        svg,
        visible,
        user);
    for (long floor :
        db.queryForList(
            "select floor_id from reservation where user_id=? and status='WAITING'",
            Long.class,
            user))
      events.afterCommit("DASHBOARD_UPDATED", null, floor, null, Map.of("resyncRequired", true));
    return auth.me(user);
  }

  private static final Set<String> TAGS =
      Set.of(
          "svg", "g", "circle", "ellipse", "rect", "path", "line", "polyline", "polygon", "title");
  private static final Set<String> NUMBERS =
      Set.of(
          "x",
          "y",
          "x1",
          "x2",
          "y1",
          "y2",
          "cx",
          "cy",
          "r",
          "rx",
          "ry",
          "width",
          "height",
          "viewBox",
          "points",
          "opacity",
          "fill-opacity",
          "stroke-opacity",
          "stroke-width",
          "stroke-dasharray",
          "stroke-miterlimit");

  static Failure invalid() {
    return new Failure("INVALID_AVATAR", 400);
  }

  static void validate(String svg) {
    if (svg == null
        || svg.length() > 32768
        || svg.contains("<!")
        || svg.contains("<?")
        || svg.contains("&")
        || svg.toLowerCase(Locale.ROOT).contains("url(")) throw invalid();
    byte[] bytes = svg.getBytes(StandardCharsets.UTF_8);
    if (bytes.length > 32768) throw invalid();
    try {
      var factory = DocumentBuilderFactory.newDefaultInstance();
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
      factory.setAttribute("jdk.xml.maxElementDepth", 48);
      var parser = factory.newDocumentBuilder();
      parser.setErrorHandler(new org.xml.sax.helpers.DefaultHandler());
      var root = parser.parse(new java.io.ByteArrayInputStream(bytes)).getDocumentElement();
      if (!"svg".equals(root.getTagName())) throw invalid();
      check(root);
    } catch (Exception e) {
      throw invalid();
    }
  }

  static void check(Element element) {
    String tag = element.getTagName();
    if (!TAGS.contains(tag)) throw invalid();
    var attrs = element.getAttributes();
    for (int i = 0; i < attrs.getLength(); i++) {
      var attr = attrs.item(i);
      String key = attr.getNodeName(), v = attr.getNodeValue();
      boolean safe =
          switch (key) {
            case "xmlns" -> tag.equals("svg") && v.equals("http://www.w3.org/2000/svg");
            case "fill", "stroke" -> v.matches("#[a-fA-F0-9]{3,8}|[a-zA-Z]+|rgba?\\([0-9., %]+\\)");
            case "stroke-linecap", "stroke-linejoin", "fill-rule" ->
                v.matches("butt|square|round|bevel|miter|evenodd|nonzero");
            case "transform" ->
                v.matches("(?:translate|scale|rotate|matrix|skewX|skewY)\\([0-9eE+., -]+\\)");
            case "d" -> v.matches("[MmZzLlHhVvCcSsQqTtAa0-9eE+., -]+");
            default -> NUMBERS.contains(key) && v.matches("[0-9eE+.,% -]+");
          };
      if (!safe) throw invalid();
    }
    for (Node n = element.getFirstChild(); n != null; n = n.getNextSibling()) {
      if (n instanceof Element child && !tag.equals("title")) check(child);
      else if (n.getNodeType() != Node.TEXT_NODE
          || !tag.equals("title") && !n.getTextContent().isBlank()) throw invalid();
    }
  }
}
