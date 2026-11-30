package ma.atlaswings.backoffice.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Title, version and description shown in the API docs (Swagger UI, local only). */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

	@Bean
	OpenAPI backofficeOpenApi(ObjectProvider<BuildProperties> buildProperties) {
		BuildProperties build = buildProperties.getIfAvailable();
		String version = (build != null) ? build.getVersion() : "dev";
		return new OpenAPI().info(new Info().title("Atlas Wings Back Office API")
			.version(version)
			.description("Back office API for Atlas Wings: bookings, clients and payments. "
					+ "Times are sent in UTC (ISO-8601 with Z)."));
	}

}
