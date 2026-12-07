package ma.atlaswings.backoffice.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Phone numbers with their country code are checked with libphonenumber and saved as E.164. */
class PhoneNumbersTests {

	@Test
	void validNumbersBecomeE164() {
		assertThat(PhoneNumbers.toE164("+212650123456")).hasValue("+212650123456");
		assertThat(PhoneNumbers.toE164(" +212 650-123456 ")).hasValue("+212650123456");
		assertThat(PhoneNumbers.toE164("+33 (6) 12.34.56.78")).hasValue("+33612345678");
		assertThat(PhoneNumbers.toE164("00447400123456")).hasValue("+447400123456");
	}

	@Test
	void numbersWithoutACountryCodeAreRefused() {
		assertThat(PhoneNumbers.toE164("0650123456")).isEmpty();
		assertThat(PhoneNumbers.toE164("650123456")).isEmpty();
	}

	@Test
	void wrongNumbersAreRefused() {
		// Too short for Morocco, an unknown country code, letters, an extension.
		assertThat(PhoneNumbers.toE164("+212 6501")).isEmpty();
		assertThat(PhoneNumbers.toE164("+999 123456789")).isEmpty();
		assertThat(PhoneNumbers.toE164("+1 800 FLOWERS")).isEmpty();
		assertThat(PhoneNumbers.toE164("+212650123456 ext 12")).isEmpty();
		assertThat(PhoneNumbers.toE164("+212650123456;+33612345678")).isEmpty();
	}

	@Test
	void emptyOrHugeInputIsRefused() {
		assertThat(PhoneNumbers.toE164(null)).isEmpty();
		assertThat(PhoneNumbers.toE164("")).isEmpty();
		assertThat(PhoneNumbers.toE164("+" + "1".repeat(60))).isEmpty();
	}

}
