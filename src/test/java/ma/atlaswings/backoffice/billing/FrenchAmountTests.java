package ma.atlaswings.backoffice.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

/** The invoice's amount in French words ("Arrêté la présente facture à la somme de"). */
class FrenchAmountTests {

	@Test
	void wholeNumbersFollowTheFrenchRules() {
		assertThat(FrenchAmount.words(0)).isEqualTo("zéro");
		assertThat(FrenchAmount.words(1)).isEqualTo("un");
		assertThat(FrenchAmount.words(16)).isEqualTo("seize");
		assertThat(FrenchAmount.words(17)).isEqualTo("dix-sept");
		assertThat(FrenchAmount.words(21)).isEqualTo("vingt et un");
		assertThat(FrenchAmount.words(22)).isEqualTo("vingt-deux");
		assertThat(FrenchAmount.words(70)).isEqualTo("soixante-dix");
		assertThat(FrenchAmount.words(71)).isEqualTo("soixante et onze");
		assertThat(FrenchAmount.words(77)).isEqualTo("soixante-dix-sept");
		assertThat(FrenchAmount.words(80)).isEqualTo("quatre-vingts");
		assertThat(FrenchAmount.words(81)).isEqualTo("quatre-vingt-un");
		assertThat(FrenchAmount.words(91)).isEqualTo("quatre-vingt-onze");
		assertThat(FrenchAmount.words(99)).isEqualTo("quatre-vingt-dix-neuf");
		assertThat(FrenchAmount.words(100)).isEqualTo("cent");
		assertThat(FrenchAmount.words(101)).isEqualTo("cent un");
		assertThat(FrenchAmount.words(200)).isEqualTo("deux cents");
		assertThat(FrenchAmount.words(201)).isEqualTo("deux cent un");
		assertThat(FrenchAmount.words(1000)).isEqualTo("mille");
		assertThat(FrenchAmount.words(1001)).isEqualTo("mille un");
		assertThat(FrenchAmount.words(2000)).isEqualTo("deux mille");
		assertThat(FrenchAmount.words(80_000)).isEqualTo("quatre-vingt mille");
		assertThat(FrenchAmount.words(200_000)).isEqualTo("deux cent mille");
		assertThat(FrenchAmount.words(1_000_000)).isEqualTo("un million");
		assertThat(FrenchAmount.words(80_000_000)).isEqualTo("quatre-vingts millions");
		assertThat(FrenchAmount.words(2_000_001)).isEqualTo("deux millions un");
		assertThat(FrenchAmount.words(1_234_567_891L)).isEqualTo(
				"un milliard deux cent trente-quatre millions cinq cent soixante-sept mille huit cent quatre-vingt-onze");
	}

	@Test
	void amountsGetTheirCurrencyAndCentimes() {
		assertThat(FrenchAmount.of(new BigDecimal("4785"), "MAD"))
			.isEqualTo("Quatre mille sept cent quatre-vingt-cinq dirhams");
		assertThat(FrenchAmount.of(new BigDecimal("4785.50"), "MAD"))
			.isEqualTo("Quatre mille sept cent quatre-vingt-cinq dirhams et cinquante centimes");
		assertThat(FrenchAmount.of(new BigDecimal("836.00"), "EUR")).isEqualTo("Huit cent trente-six euros");
		assertThat(FrenchAmount.of(new BigDecimal("1"), "EUR")).isEqualTo("Un euro");
		assertThat(FrenchAmount.of(new BigDecimal("1.01"), "EUR")).isEqualTo("Un euro et un centime");
		assertThat(FrenchAmount.of(new BigDecimal("0.80"), "EUR")).isEqualTo("Quatre-vingts centimes");
		assertThat(FrenchAmount.of(BigDecimal.ZERO, "EUR")).isEqualTo("Zéro euro");
		assertThat(FrenchAmount.of(new BigDecimal("2000000"), "EUR")).isEqualTo("Deux millions d'euros");
		assertThat(FrenchAmount.of(new BigDecimal("1000000"), "MAD")).isEqualTo("Un million de dirhams");
		assertThat(FrenchAmount.of(new BigDecimal("12.345"), "EUR")).isEqualTo("Douze euros et trente-cinq centimes");
	}

}
