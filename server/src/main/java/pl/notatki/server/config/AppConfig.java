package pl.notatki.server.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import pl.notatki.server.sync.JdbcRecordStore;
import pl.notatki.server.sync.SyncEngine;

@Configuration
@org.springframework.scheduling.annotation.EnableScheduling
public class AppConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    SyncEngine syncEngine(JdbcRecordStore store, Clock clock) {
        return new SyncEngine(store, clock);
    }
}
