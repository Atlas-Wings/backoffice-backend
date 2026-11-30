package ma.atlaswings.backoffice.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ma.atlaswings.backoffice.common.ApiException;
import org.junit.jupiter.api.Test;

/** ACC-06: 10 to 128 characters, not common, not the email. */
class PasswordPolicyTests {

	private final PasswordPolicy policy = new PasswordPolicy();

	@Test
	void goodPasswordPasses() {
		assertThat(this.policy.problems("blue-camel-rides-at-dawn", "owner@example.com")).isEmpty();
	}

	@Test
	void lengthLimits() {
		assertThat(this.policy.problems("a".repeat(9) + "Z", "x@example.com")).isEmpty();
		assertThat(this.policy.problems("abcdefgh9", "x@example.com")).containsExactly(PasswordPolicy.TOO_SHORT);
		assertThat(this.policy.problems("k".repeat(128), "x@example.com")).isEmpty();
		assertThat(this.policy.problems("k".repeat(129), "x@example.com")).containsExactly(PasswordPolicy.TOO_LONG);
		assertThat(this.policy.problems(null, "x@example.com")).containsExactly(PasswordPolicy.TOO_SHORT);
	}

	@Test
	void commonPasswordsAreRefusedWithoutCase() {
		assertThat(this.policy.problems("Password123", "x@example.com")).containsExactly(PasswordPolicy.TOO_COMMON);
		assertThat(this.policy.problems("QWERTYUIOP", "x@example.com")).containsExactly(PasswordPolicy.TOO_COMMON);
		assertThat(this.policy.problems("1234567890", "x@example.com")).containsExactly(PasswordPolicy.TOO_COMMON);
	}

	@Test
	void emailIsRefused() {
		assertThat(this.policy.problems("Owner@Example.com", "owner@example.com"))
			.containsExactly(PasswordPolicy.SAME_AS_EMAIL);
	}

	@Test
	void checkThrows422WithAllReasons() {
		assertThatThrownBy(() -> this.policy.check("x@y.ma", "x@y.ma")).isInstanceOfSatisfying(ApiException.class,
				(ex) -> {
					assertThat(ex.getStatus().value()).isEqualTo(422);
					assertThat(ex.getCode()).isEqualTo("weak_password");
					assertThat(ex.getReasons()).containsExactly(PasswordPolicy.TOO_SHORT, PasswordPolicy.SAME_AS_EMAIL);
				});
	}

}
