package ma.atlaswings.backoffice.workspace;

import java.util.List;
import java.util.Optional;

import ma.atlaswings.backoffice.storage.ImageStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * One-time move (V27): a favicon saved before V27 is a file in the image storage (favicon_key).
 * At startup its bytes go into favicon_bytes and the file is deleted. When the file is missing,
 * the favicon is cleared (the frontend shows the default icon). Nothing to do: nothing happens.
 */
@Component
public class FaviconFileMigration {

	private static final Logger logger = LoggerFactory.getLogger(FaviconFileMigration.class);

	private final JdbcTemplate jdbc;

	private final ImageStorage storage;

	private final TransactionTemplate transaction;

	public FaviconFileMigration(JdbcTemplate jdbc, ImageStorage storage, TransactionTemplate transaction) {
		this.jdbc = jdbc;
		this.storage = storage;
		this.transaction = transaction;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void onStartup() {
		run();
	}

	/** @return "moved", "cleared" or "none" */
	public String run() {
		String result = this.transaction.execute((status) -> {
			List<String> keys = this.jdbc.queryForList("""
					SELECT favicon_key FROM workspace_settings
					WHERE id = 1 AND favicon_key IS NOT NULL AND favicon_bytes IS NULL FOR UPDATE""", String.class);
			if (keys.isEmpty()) {
				return "none";
			}
			String key = keys.get(0);
			Optional<byte[]> bytes = this.storage.read(key);
			if (bytes.isPresent() && bytes.get().length > 0 && bytes.get().length <= 512 * 1024) {
				this.jdbc.update("""
						UPDATE workspace_settings SET favicon_bytes = ?, favicon_size_bytes = ?, favicon_key = NULL
						WHERE id = 1""", bytes.get(), bytes.get().length);
				return "moved:" + key;
			}
			this.jdbc.update("""
					UPDATE workspace_settings SET favicon_key = NULL, favicon_content_type = NULL,
					       favicon_size_bytes = NULL, favicon_version = NULL WHERE id = 1""");
			return "cleared:" + key;
		});
		if (result == null || "none".equals(result)) {
			return "none";
		}
		String key = result.substring(result.indexOf(':') + 1);
		// After the commit: the old file is not needed any more.
		this.storage.delete(key);
		if (result.startsWith("moved")) {
			logger.info("Favicon moved from the image storage into the database");
			return "moved";
		}
		logger.warn("Favicon file was missing from the image storage: the favicon was cleared (default icon)");
		return "cleared";
	}

}
