package ma.atlaswings.backoffice.configuration.logo;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The real HTTP client and DNS for the brand logo fetch (tests use fakes instead). */
@Configuration(proxyBeanMethods = false)
public class LogoFetchConfig {

	@Bean
	LogoFinder logoFinder() {
		return new LogoFinder(HttpTransport.system(), HostResolver.system());
	}

}
