package ma.atlaswings.backoffice.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PhonesTests {

	@Test
	void keepsPlusAndDigitsOnly() {
		assertThat(Phones.normalize("+212 6 12-34-56-78")).isEqualTo("+212612345678");
		assertThat(Phones.normalize(" (0612) 34.56.78 ")).isEqualTo("0612345678");
		assertThat(Phones.normalize("12345678")).isEqualTo("12345678");
		assertThat(Phones.normalize("+123456789012345")).isEqualTo("+123456789012345");
	}

	@Test
	void emptyMeansNoPhone() {
		assertThat(Phones.normalize(null)).isNull();
		assertThat(Phones.normalize("   ")).isNull();
	}

	@Test
	void refusesBadNumbers() {
		for (String bad : new String[] { "1234567", "+1234567890123456", "06 12 ab 34 56", "06+12345678",
				"++212612345678", "+", "0612345678 ext 2", "٠٦١٢٣٤٥٦٧٨" }) {
			assertThatThrownBy(() -> Phones.normalize(bad)).as(bad)
				.isInstanceOfSatisfying(ApiException.class,
						(ex) -> assertThat(ex.getCode()).isEqualTo("invalid_phone"));
		}
	}

}
