package ma.atlaswings.backoffice.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** The first OWNER is created once, its password is written once and never logged. */
@ExtendWith(OutputCaptureExtension.class)
class OwnerBootstrapIntegrationTests extends IntegrationTestBase {

	private static final Pattern PASSWORD_LINE = Pattern.compile("password: (\\S+)");

	@Autowired
	private OwnerBootstrap bootstrap;

	@Test
	void createsTheOwnerOnceAndNeverLogsThePassword(CapturedOutput output) throws Exception {
		this.bootstrap.bootstrap();

		User owner = this.users.findByEmail("admin@atlaswings.ma").orElseThrow();
		assertThat(owner.getRole()).isEqualTo(Role.OWNER);
		String content = Files.readString(BOOTSTRAP_FILE);
		assertThat(content).contains("email: admin@atlaswings.ma");
		String password = password(content);
		assertThat(password).hasSizeGreaterThanOrEqualTo(24);
		assertThat(owner.getPasswordHash()).doesNotContain(password).startsWith("{argon2");
		if (Files.getFileStore(BOOTSTRAP_FILE.toAbsolutePath().getParent()).supportsFileAttributeView("posix")) {
			assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(BOOTSTRAP_FILE)))
				.isEqualTo("rw-------");
		}
		assertThat(output.getAll()).contains("created OWNER admin@atlaswings.ma").doesNotContain(password);

		// The password from the file works.
		assertThat(client().login("admin@atlaswings.ma", password).statusCode()).isEqualTo(200);

		// Second run: nothing changes, the file is not rewritten.
		this.bootstrap.bootstrap();
		assertThat(this.users.count()).isEqualTo(1);
		assertThat(Files.readString(BOOTSTRAP_FILE)).isEqualTo(content);
		assertThat(output.getAll()).doesNotContain(password);
	}

	@Test
	void doesNothingWhenAnOwnerExists() throws Exception {
		user("someone@example.com", Role.OWNER);

		this.bootstrap.bootstrap();

		assertThat(this.users.findByEmail("admin@atlaswings.ma")).isEmpty();
		assertThat(BOOTSTRAP_FILE).doesNotExist();
	}

	@Test
	void doesNothingWhenThePasswordFileExists() throws Exception {
		Files.createDirectories(BOOTSTRAP_FILE.getParent());
		Files.writeString(BOOTSTRAP_FILE, "old content");

		this.bootstrap.bootstrap();

		assertThat(this.users.count()).isZero();
		assertThat(Files.readString(BOOTSTRAP_FILE)).isEqualTo("old content");
	}

	private static String password(String content) {
		Matcher matcher = PASSWORD_LINE.matcher(content);
		assertThat(matcher.find()).isTrue();
		return matcher.group(1);
	}

}
