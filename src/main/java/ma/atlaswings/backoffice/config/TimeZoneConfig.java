package ma.atlaswings.backoffice.config;

import java.util.TimeZone;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * Sets the JVM default time zone to the business time zone (Africa/Casablanca by default),
 * so the app does not depend on the time zone of the server it runs on.
 */
@Configuration(proxyBeanMethods = false)
public class TimeZoneConfig {

	TimeZoneConfig(@Value("${app.time-zone}") String timeZone) {
		TimeZone.setDefault(TimeZone.getTimeZone(timeZone));
	}

}
