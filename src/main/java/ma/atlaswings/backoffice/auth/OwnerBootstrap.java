package ma.atlaswings.backoffice.auth;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Map;
import java.util.Set;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.Emails;
import ma.atlaswings.backoffice.config.AppProperties;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import ma.atlaswings.backoffice.user.UserRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Creates the first OWNER on startup, once.
 * <ul>
 * <li>An OWNER exists, or the password file already exists: do nothing.</li>
 * <li>Otherwise: make a random 32-character password, write it ONCE to the password
 * file (mode 600), then create the OWNER with only the hash of it.</li>
 * </ul>
 * The password is never logged. If the file cannot be written, no OWNER is created (so
 * there is never an OWNER whose password nobody knows); the app still starts.
 */
@Component
public class OwnerBootstrap implements ApplicationRunner {

	private static final Logger logger = LoggerFactory.getLogger(OwnerBootstrap.class);

	private static final String OWNER_DISPLAY_NAME = "Owner";

	private static final int PASSWORD_LENGTH = 32;

	/** No look-alike characters (0/O, 1/l/I), easy to type. */
	private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789-_.!@#%+=";

	private final SecureRandom random = new SecureRandom();

	private final UserRepository users;

	private final PasswordEncoder passwordEncoder;

	private final TransactionTemplate transaction;

	private final AuditLog auditLog;

	private final Clock clock;

	private final String ownerEmail;

	private final Path passwordFile;

	public OwnerBootstrap(UserRepository users, PasswordEncoder passwordEncoder, TransactionTemplate transaction,
			AuditLog auditLog, Clock clock, AppProperties properties) {
		this.users = users;
		this.auditLog = auditLog;
		this.passwordEncoder = passwordEncoder;
		this.transaction = transaction;
		this.clock = clock;
		this.ownerEmail = Emails.normalize(properties.bootstrap().ownerEmail());
		this.passwordFile = properties.bootstrap().passwordFile();
	}

	@Override
	public void run(ApplicationArguments args) {
		bootstrap();
	}

	/** Safe to call many times. */
	public void bootstrap() {
		if (this.users.existsByRole(Role.OWNER)) {
			return;
		}
		if (Files.exists(this.passwordFile)) {
			logger.warn("Owner bootstrap: no OWNER, but {} already exists. Nothing done. "
					+ "Delete the file and restart to create the OWNER again.", this.passwordFile);
			return;
		}
		if (this.users.findByEmail(this.ownerEmail).isPresent()) {
			logger.warn("Owner bootstrap: no OWNER, but user {} exists with another role. Nothing done.",
					this.ownerEmail);
			return;
		}
		String password = newPassword();
		try {
			writePasswordFile(password);
		}
		catch (IOException | RuntimeException ex) {
			logger.error("Owner bootstrap: could not write {} ({}). No OWNER created. "
					+ "Check that the folder exists and the app user can write to it.", this.passwordFile,
					ex.getClass().getSimpleName());
			return;
		}
		try {
			this.transaction.executeWithoutResult((status) -> {
				User owner = this.users.saveAndFlush(User.active(this.ownerEmail, this.passwordEncoder.encode(password),
						OWNER_DISPLAY_NAME, Role.OWNER, null, this.clock.instant()));
				this.auditLog.record(AuditAction.OWNER_CREATED, null, AuditLog.TARGET_USER, owner.getId(), null,
						Map.of("email", owner.getEmail(), "role", Role.OWNER));
			});
		}
		catch (RuntimeException ex) {
			deletePasswordFile();
			throw ex;
		}
		logger.info("Owner bootstrap: created OWNER {}. The one-time password is in {}. "
				+ "Read it, log in, then delete the file.", this.ownerEmail, this.passwordFile);
	}

	private String newPassword() {
		StringBuilder password = new StringBuilder(PASSWORD_LENGTH);
		for (int i = 0; i < PASSWORD_LENGTH; i++) {
			password.append(ALPHABET.charAt(this.random.nextInt(ALPHABET.length())));
		}
		return password.toString();
	}

	private void writePasswordFile(String password) throws IOException {
		Path parent = this.passwordFile.toAbsolutePath().getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		String content = """
				Atlas Wings back office: first OWNER account
				email: %s
				password: %s

				Log in, then delete this file.
				""".formatted(this.ownerEmail, password);
		boolean posix = Files.getFileStore(parent).supportsFileAttributeView("posix");
		if (posix) {
			Set<PosixFilePermission> ownerOnly = PosixFilePermissions.fromString("rw-------");
			Files.createFile(this.passwordFile, PosixFilePermissions.asFileAttribute(ownerOnly));
		}
		else {
			// Windows (local dev only): no POSIX modes. CREATE_NEW still refuses an existing file.
			Files.createFile(this.passwordFile);
		}
		try {
			Files.writeString(this.passwordFile, content, StandardCharsets.UTF_8, StandardOpenOption.WRITE,
					StandardOpenOption.TRUNCATE_EXISTING);
		}
		catch (IOException ex) {
			deletePasswordFile();
			throw ex;
		}
	}

	private void deletePasswordFile() {
		try {
			Files.deleteIfExists(this.passwordFile);
		}
		catch (IOException ex) {
			logger.error("Owner bootstrap: could not delete {}", this.passwordFile);
		}
	}

}
