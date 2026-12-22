package ma.atlaswings.backoffice.integration;

import java.util.LinkedHashMap;
import java.util.Map;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The keys made to be public (no login): the active Turnstile site key and Google Maps browser key from Settings ›
 * Integrations, or null (the frontend keeps its built-in value).
 */
@Tag(name = "Public")
@RestController
public class PublicKeysController {

	private final IntegrationKeys keys;

	public PublicKeysController(IntegrationKeys keys) {
		this.keys = keys;
	}

	@Operation(summary = "Public keys", description = "{turnstileSiteKey, mapsBrowserKey}: null when not set here.")
	@GetMapping("/api/public/keys")
	public Map<String, String> keys() {
		Map<String, String> body = new LinkedHashMap<>();
		body.put("turnstileSiteKey", this.keys.active("turnstile", "site_key"));
		body.put("mapsBrowserKey", this.keys.active("maps", "browser_key"));
		return body;
	}

}
