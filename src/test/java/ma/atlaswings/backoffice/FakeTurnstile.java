package ma.atlaswings.backoffice;

import java.util.concurrent.atomic.AtomicInteger;

import ma.atlaswings.backoffice.turnstile.TurnstileClient;

/**
 * Cloudflare's siteverify without the network, answering like Cloudflare does for its public test
 * secrets: 1x... passes, 2x... fails. Token "fail-token" fails, "unreachable" throws (network
 * down).
 */
public class FakeTurnstile implements TurnstileClient {

	public final AtomicInteger calls = new AtomicInteger();

	public volatile String lastRemoteIp;

	@Override
	public boolean verify(String secret, String token, String remoteIp) {
		this.calls.incrementAndGet();
		this.lastRemoteIp = remoteIp;
		if ("unreachable".equals(token)) {
			throw new IllegalStateException("connect timed out");
		}
		if (secret.startsWith("2x")) {
			return false;
		}
		return secret.startsWith("1x") && !"fail-token".equals(token);
	}

}
