package com.restroom.queue;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class AvatarTest {
  @Test
  void strictSvg() {
    AvatarApi.validate(
        "<svg viewBox='0 0 24 24'><title>Me</title><g fill='#f00'><path d='M1 1L4 2Z'/></g></svg>");
    for (String fragment :
        new String[] {
          "<script/>",
          "<foreignObject/>",
          "<image/>",
          "<style/>",
          "<g onload='x'/>",
          "<circle fill='url(http://example.org)'/>",
          "<g href='#a'/>",
          "<g style='display:none'/>",
          "<g xmlns='http://example.org'/>",
          "<title>" + "آ".repeat(16500) + "</title>",
          "<path d='&amp;'/>",
          "<g>".repeat(100) + "</g>".repeat(100)
        }) {
      var failure =
          assertThrows(Failure.class, () -> AvatarApi.validate("<svg>" + fragment + "</svg>"));
      assertEquals("INVALID_AVATAR", failure.getMessage());
      assertEquals(400, failure.status);
    }
    assertThrows(
        Failure.class, () -> AvatarApi.validate("<!DOCTYPE svg [<!ENTITY x 'test'>]><svg/>"));
  }
}
