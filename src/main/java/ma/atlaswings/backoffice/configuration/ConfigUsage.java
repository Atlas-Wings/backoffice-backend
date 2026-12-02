package ma.atlaswings.backoffice.configuration;

import java.util.UUID;

import org.springframework.stereotype.Component;

/**
 * How much each configuration item is used. Products (Module 3) and requests (Module 4) do
 * not exist yet, so every count is 0 for now; those modules fill these methods in. Nothing in
 * Configuration is ever deleted (owner decision): items are only deactivated.
 */
@Component
public class ConfigUsage {

	/** Products in this category (Module 3). */
	public long productCount(UUID categoryId) {
		return 0;
	}

	/** Requests that came from this brand (Module 4). */
	public long requestCount(UUID brandId) {
		return 0;
	}

	/** Requests from this channel in the last 30 days (Module 4). */
	public long requestCount30d(UUID channelId) {
		return 0;
	}

}
