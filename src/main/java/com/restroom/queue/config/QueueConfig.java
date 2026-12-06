package com.restroom.queue.config;
import java.time.Clock;
import org.springframework.context.annotation.*;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.*;
import com.restroom.queue.reservation.*;
@Configuration @EnableScheduling @EnableConfigurationProperties(QueueProperties.class)
public class QueueConfig {
 @Bean Clock clock(){return Clock.systemUTC();}
 @Bean Scheduler scheduler(QueueService queue){return new Scheduler(queue);}
 public static class Scheduler {
  private final QueueService queue;Scheduler(QueueService q){queue=q;}
  @Scheduled(fixedDelayString="${app.queue.scheduler-interval:5s}") public void run(){queue.tick();}
  @Scheduled(fixedDelayString="${app.queue.cleanup-interval:24h}") public void cleanup(){queue.cleanup();}
 }
}

