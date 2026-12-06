package com.restroom.queue;
import com.restroom.queue.notification.sms.TurnSms;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.*;
import org.springframework.jdbc.core.JdbcTemplate;
class TurnSmsTest {
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.CsvSource({"SUCCESS,ACCEPTED","FAILED,FAILED","NONE,UNKNOWN","UNRECOGNIZED,UNKNOWN","EMPTY,UNKNOWN"})
 void sendsNotificationWithConfiguredAuthorization(String providerStatus,String expectedStatus) throws Exception {
  var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
  var captured=new java.util.concurrent.atomic.AtomicReference<String>();
  var authorization=new java.util.concurrent.atomic.AtomicReference<String>();
  server.createContext("/send",exchange->{
   authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
   captured.set(new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
   if(providerStatus.equals("EMPTY")){exchange.sendResponseHeaders(200,-1);}
   else {
    byte[] body=("{\"sendingStatus\":\""+providerStatus+"\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type","application/json");
    exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);
   }
   exchange.close();
  });
  server.start();
  try {
   var db=mock(JdbcTemplate.class);
   when(db.update("update sms_outbox set status='SENDING',updated_at=systimestamp where id=? and status='PENDING'","id")).thenReturn(1);
   when(db.queryForList(anyString(),eq("id"))).thenReturn(java.util.List.of(java.util.Map.of(
     "STATUS","READY","VERSION",1L,"READY_VERSION",1L,"ENABLED",1,
     "MOBILE_NUMBER","09123456789","MESSAGE_TEXT","Notification test")));
   when(db.queryForObject(anyString(),eq(OffsetDateTime.class),eq("id"))).thenReturn(OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(5));
   var sms=new TurnSms(db,Clock.systemUTC(),true,"http://127.0.0.1:"+server.getAddress().getPort()+"/send","NOTIFICATION",5,3,"Authorization","Bearer test-only-token");
   sms.deliver("id");
   assertEquals("Bearer test-only-token",authorization.get());
   assertTrue(captured.get().contains("\"messageType\":\"NOTIFICATION\""));
   verify(db).update("update sms_outbox set status=?,updated_at=systimestamp where id=?",expectedStatus,"id");
  } finally {server.stop(0);}
 }
 @Test void payloadMatchesGatewayContract(){var p=TurnSms.payload("unique-id",TurnSms.message("RQ-42"),"09123456789",5,3,"NOTIFICATION");assertEquals(6,p.size());assertEquals("unique-id",p.get("messageId"));assertEquals("09123456789",p.get("mobileNumber"));assertEquals(5,p.get("priorityNumber"));assertEquals(3,p.get("ttl"));assertEquals("NOTIFICATION",p.get("messageType"));assertTrue(p.get("messageText").toString().contains("RQ-42"));}
 @Test void disabledSmsDoesNotEnqueueOrSend(){var db=mock(JdbcTemplate.class);var sms=new TurnSms(db,Clock.systemUTC(),false,"http://127.0.0.1:1","NOTIFICATION",5,3);sms.enqueue("id");sms.dispatch();verifyNoInteractions(db);}
 @Test void enqueuingOutsideTransactionFails(){var sms=new TurnSms(mock(JdbcTemplate.class),Clock.systemUTC(),true,"http://127.0.0.1:1","NOTIFICATION",5,3);assertThrows(IllegalStateException.class,()->sms.enqueue("id"));}
 @Test void alreadyClaimedMessageIsNotResent(){var db=mock(JdbcTemplate.class);var sms=new TurnSms(db,Clock.systemUTC(),true,"http://127.0.0.1:1","NOTIFICATION",5,3);sms.deliver("id");verify(db).update("update sms_outbox set status='SENDING',updated_at=systimestamp where id=? and status='PENDING'","id");verifyNoMoreInteractions(db);}
 @Test void registrationMobileValidation(){try(var factory=jakarta.validation.Validation.buildDefaultValidatorFactory()){var validator=factory.getValidator();for(String mobile:new String[]{null,"","09123456789"})assertTrue(validator.validate(new AuthApi.Register("T","U","validuser","password123","password123",null,mobile)).isEmpty());assertFalse(validator.validate(new AuthApi.Register("T","U","validuser","password123","password123",null,"12345")).isEmpty());}}}

