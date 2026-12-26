package com.restroom.queue;
import com.restroom.queue.notification.sms.TurnSms;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.*;
import org.springframework.jdbc.core.JdbcTemplate;
@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
class TurnSmsTest {
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.CsvSource({"SUCCESS,ACCEPTED","FAILED,FAILED","NONE,UNKNOWN","UNRECOGNIZED,UNKNOWN","EMPTY,UNKNOWN","HTTP_ERROR,FAILED","HTML_413,FAILED","INVALID_JSON,UNKNOWN"})
 void sendsNotificationWithConfiguredAuthorization(String providerStatus,String expectedStatus,org.springframework.boot.test.system.CapturedOutput output) throws Exception {
  var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
  var captured=new java.util.concurrent.atomic.AtomicReference<String>();
  var authorization=new java.util.concurrent.atomic.AtomicReference<String>();
  var contentLength=new java.util.concurrent.atomic.AtomicReference<String>();
  var contentType=new java.util.concurrent.atomic.AtomicReference<String>();
  server.createContext("/send",exchange->{
   authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
   contentLength.set(exchange.getRequestHeaders().getFirst("Content-Length"));
   contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
   captured.set(new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
   if(providerStatus.equals("EMPTY")){exchange.sendResponseHeaders(200,-1);}
   else {
    String response=providerStatus.equals("HTTP_ERROR")
      ? "{\"type\":\"BMI_AUTHORIZATION_ERROR\",\"code\":\"AUTH_FAILED\",\"message\":\"Bearer test-only-token 09123456789 Notification test\\nrejected\"}"
      : providerStatus.equals("HTML_413") ? "<html>413 Request Entity Too Large</html>"
      : providerStatus.equals("INVALID_JSON") ? "not-json" : "{\"sendingStatus\":\""+providerStatus+"\"}";
    byte[] body=response.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type",providerStatus.equals("HTML_413")?"text/html":"application/json");
    exchange.sendResponseHeaders(providerStatus.equals("HTTP_ERROR")?401:providerStatus.equals("HTML_413")?413:200,body.length);exchange.getResponseBody().write(body);
   }
   exchange.close();
  });
  server.start();
  try {
   var db=mock(JdbcTemplate.class);
   when(db.update("update sms_outbox set status='SENDING',updated_at=current_timestamp where id=? and status='PENDING'","id")).thenReturn(1);
   when(db.queryForList(anyString(),eq("id"))).thenReturn(java.util.List.of(java.util.Map.of(
     "STATUS","READY","VERSION",1L,"READY_VERSION",1L,"ENABLED",1,
     "MOBILE_NUMBER","09123456789","MESSAGE_TEXT",TurnSms.message("RQ-63"))));
   when(db.queryForObject(anyString(),eq(OffsetDateTime.class),eq("id"))).thenReturn(OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(5));
   var sms=new TurnSms(db,Clock.systemUTC(),true,"http://127.0.0.1:"+server.getAddress().getPort()+"/send","NOTIFICATION",5,3,"Authorization","Bearer test-only-token");
   sms.deliver("id");
   assertEquals("Bearer test-only-token",authorization.get());
   assertTrue(captured.get().contains("\"messageType\":\"NOTIFICATION\""));
   assertFalse(captured.get().contains("\"messageId\""));
   verify(db).update("update sms_outbox set status=?,updated_at=current_timestamp where id=?",expectedStatus,"id");
   assertEquals("application/json",contentType.get());
   assertEquals(String.valueOf(captured.get().getBytes(java.nio.charset.StandardCharsets.UTF_8).length),contentLength.get());
   assertTrue(output.getAll().contains("Messenger gateway request: outboxId=id"));
   assertFalse(output.getAll().contains("test-only-token"));
   assertFalse(output.getAll().contains("09123456789"));
   assertTrue(output.getAll().contains("method=POST"));
   assertTrue(output.getAll().contains("body="+captured.get().replace("09123456789","[REDACTED]")));
   assertTrue(output.getAll().contains("payloadBytes="+captured.get().getBytes(java.nio.charset.StandardCharsets.UTF_8).length));
   if(providerStatus.equals("HTTP_ERROR")) {
    assertTrue(output.getAll().contains("httpStatus=401"));
    assertTrue(output.getAll().contains("AUTH_FAILED"));
    assertTrue(output.getAll().contains("[REDACTED]"));
   } else if(providerStatus.equals("HTML_413")) {
    assertTrue(output.getAll().contains("httpStatus=413"));
    assertTrue(output.getAll().contains("contentType=text/html"));
    assertTrue(output.getAll().contains("<html>413 Request Entity Too Large</html>"));
   } else if(providerStatus.equals("INVALID_JSON")) {
    assertTrue(output.getAll().contains("Messenger gateway invalid JSON response:"));
   } else {
    assertTrue(output.getAll().contains("httpStatus=200"));
    assertTrue(output.getAll().contains("outboxStatus="+expectedStatus));
   }
  } finally {server.stop(0);}
 }
 @Test void payloadMatchesGatewayContract(){var p=TurnSms.payload(TurnSms.message("RQ-42"),"09123456789",5,3,"NOTIFICATION");assertEquals(5,p.size());assertFalse(p.containsKey("messageId"));assertEquals("09123456789",p.get("mobileNumber"));assertEquals(5,p.get("priorityNumber"));assertEquals(3,p.get("ttl"));assertEquals("NOTIFICATION",p.get("messageType"));assertTrue(p.get("messageText").toString().contains("RQ-42"));}
 @Test void disabledSmsDoesNotEnqueueOrSend(){var db=mock(JdbcTemplate.class);var sms=new TurnSms(db,Clock.systemUTC(),false,"http://127.0.0.1:1","NOTIFICATION",5,3);sms.enqueue("id");sms.dispatch();verifyNoInteractions(db);}
 @Test void enqueuingOutsideTransactionFails(){var sms=new TurnSms(mock(JdbcTemplate.class),Clock.systemUTC(),true,"http://127.0.0.1:1","NOTIFICATION",5,3);assertThrows(IllegalStateException.class,()->sms.enqueue("id"));}
 @Test void alreadyClaimedMessageIsNotResent(){var db=mock(JdbcTemplate.class);var sms=new TurnSms(db,Clock.systemUTC(),true,"http://127.0.0.1:1","NOTIFICATION",5,3);sms.deliver("id");verify(db).update("update sms_outbox set status='SENDING',updated_at=current_timestamp where id=? and status='PENDING'","id");verifyNoMoreInteractions(db);}
 @Test void registrationMobileValidation(){try(var factory=jakarta.validation.Validation.buildDefaultValidatorFactory()){var validator=factory.getValidator();for(String mobile:new String[]{null,"","09123456789"})assertTrue(validator.validate(new AuthApi.Register("T","U","validuser","password123","password123",null,mobile)).isEmpty());assertFalse(validator.validate(new AuthApi.Register("T","U","validuser","password123","password123",null,"12345")).isEmpty());}}}

