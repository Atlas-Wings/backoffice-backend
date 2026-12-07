package ma.atlaswings.backoffice.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Turns on @Scheduled jobs (the booking lock job, Module 4). */
@Configuration
@EnableScheduling
public class SchedulingConfig {

}
