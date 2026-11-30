package ma.atlaswings.backoffice.ping;

import java.time.Instant;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Simple public check that the API answers. No data, no login. */
@RestController
@Tag(name = "Ping", description = "Check that the API answers")
public class PingController {

	@GetMapping("/api/ping")
	@Operation(summary = "Check that the API answers",
			description = "Public, no login. Returns \"ok\" and the server time in UTC.")
	public PingResponse ping() {
		return new PingResponse("ok", Instant.now());
	}

	public record PingResponse(@Schema(description = "Always \"ok\"", example = "ok") String status,
			@Schema(description = "Server time in UTC", example = "2026-11-30T14:03:41Z") Instant time) {
	}

}
