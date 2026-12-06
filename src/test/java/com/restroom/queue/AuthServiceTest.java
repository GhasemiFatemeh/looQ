package com.restroom.queue;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.Duration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
class AuthServiceTest {
 AuthService service=new AuthService(mock(JdbcTemplate.class),new BCryptPasswordEncoder(),new AuthProperties(true,Duration.ofMinutes(15),Duration.ofDays(7),8,""),mock(JwtEncoder.class));
 @Test void normalization(){assertEquals("alice",AuthService.normalize(" ALIce "));}
 @Test void mismatch(){assertEquals("PASSWORD_MISMATCH",assertThrows(Failure.class,()->service.validate("password1","password2")).getMessage());}
 @Test void shortPassword(){assertEquals("INVALID_PASSWORD",assertThrows(Failure.class,()->service.validate("short","short")).getMessage());}
 @Test void bcryptByteLimit(){String p="é".repeat(40);assertThrows(Failure.class,()->service.validate(p,p));}
 @Test void validPassword(){assertDoesNotThrow(()->service.validate("password1","password1"));}
 @Test void hashIsNotToken(){assertEquals(64,AuthService.hash("refresh").length());assertNotEquals("refresh",AuthService.hash("refresh"));}
 @Test void registrationDisabled(){var s=new AuthService(mock(JdbcTemplate.class),new BCryptPasswordEncoder(),new AuthProperties(false,Duration.ofMinutes(15),Duration.ofDays(7),8,""),mock(JwtEncoder.class));assertEquals("REGISTRATION_DISABLED",assertThrows(Failure.class,()->s.register(new AuthApi.Register("a","b","alice","password1","password1",null))).getMessage());}
 @Test void throttling(){var r=new RateLimit();for(int i=0;i<10;i++)assertTrue(r.allow("a"));assertFalse(r.allow("a"));assertTrue(r.allow("b"));}
}
