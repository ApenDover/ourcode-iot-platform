package ts.andrey.eventservice.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
public class ClockConfig {

    /**
     * Текущий момент для интервала по умолчанию; в тестах подменяется фиксированными часами.
     */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

}
