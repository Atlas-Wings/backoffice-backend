package ma.atlaswings.backoffice.mail;

import java.util.function.Supplier;

/**
 * Sends with Resend using the API key of the moment (Settings › Integrations, else the env); none = only logged.
 * One Resend client per key, made again when the key changes.
 */
class KeyedMailSender implements MailSender {

	private final Supplier<String> apiKey;

	private final String from;

	private final LoggingMailSender logging = new LoggingMailSender();

	private volatile String currentKey;

	private volatile ResendMailSender current;

	private final ResendUsageListener usage;

	KeyedMailSender(Supplier<String> apiKey, String from) {
		this(apiKey, from, null);
	}

	KeyedMailSender(Supplier<String> apiKey, String from, ResendUsageListener usage) {
		this.apiKey = apiKey;
		this.from = from;
		this.usage = usage;
	}

	@Override
	public void send(MailMessage message) {
		String key = this.apiKey.get();
		if (key == null || key.isBlank()) {
			this.logging.send(message);
			return;
		}
		ResendMailSender sender = this.current;
		if (sender == null || !key.equals(this.currentKey)) {
			sender = new ResendMailSender(key, this.from, this.usage);
			this.current = sender;
			this.currentKey = key;
		}
		sender.send(message);
	}

}
