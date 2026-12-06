package com.restroom.queue;
import com.restroom.queue.notification.sms.TurnSms;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.*;
import org.springframework.jdbc.core.JdbcTemplate;
class TurnSmsTest {
 @Test void payloadMatchesGatewayContract(){var p=TurnSms.payload("unique-id",TurnSms.message("RQ-42"),"09123456789",5,3,"OTP");assertEquals(6,p.size());assertEquals("unique-id",p.get("messageId"));assertEquals("09123456789",p.get("mobileNumber"));assertEquals(5,p.get("priorityNumber"));assertEquals(3,p.get("ttl"));assertEquals("OTP",p.get("messageType"));assertTrue(p.get("messageText").toString().contains("RQ-42"));}
 @Test void disabledSmsDoesNotEnqueueOrSend(){var db=mock(JdbcTemplate.class);var sms=new TurnSms(db,Clock.systemUTC(),false,"http://127.0.0.1:1","OTP",5,3);sms.enqueue("id");sms.dispatch();verifyNoInteractions(db);}
 @Test void enqueuingOutsideTransactionFails(){var sms=new TurnSms(mock(JdbcTemplate.class),Clock.systemUTC(),true,"http://127.0.0.1:1","OTP",5,3);assertThrows(IllegalStateException.class,()->sms.enqueue("id"));}
 @Test void alreadyClaimedMessageIsNotResent(){var db=mock(JdbcTemplate.class);var sms=new TurnSms(db,Clock.systemUTC(),true,"http://127.0.0.1:1","OTP",5,3);sms.deliver("id");verify(db).update("update sms_outbox set status='SENDING',updated_at=systimestamp where id=? and status='PENDING'","id");verifyNoMoreInteractions(db);}
 @Test void registrationMobileValidation(){try(var factory=jakarta.validation.Validation.buildDefaultValidatorFactory()){var validator=factory.getValidator();for(String mobile:new String[]{null,"","09123456789"})assertTrue(validator.validate(new AuthApi.Register("T","U","validuser","password123","password123",null,mobile)).isEmpty());assertFalse(validator.validate(new AuthApi.Register("T","U","validuser","password123","password123",null,"12345")).isEmpty());}}}

