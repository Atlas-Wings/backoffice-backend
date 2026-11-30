package ma.atlaswings.backoffice.ping;

import java.time.Instant;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Simple public check that the API answers. No data, no login. */
@RestController
public class PingController {

	@GetMapping("/api/ping")
	public PingResponse ping() {
		return new PingResponse("ok", Instant.now());
	}

	public record PingResponse(String status, Instant time) {
	}

}
