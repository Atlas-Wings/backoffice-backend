package ma.atlaswings.backoffice.product;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** The slug rules, and the naming the V29 migration uses for existing products. */
class SlugsTests {

	@Test
	void textIsCleaned() {
		assertThat(Slugs.normalize("  Valet  Eureka_Été! ")).isEqualTo("valet-eureka-ete");
		assertThat(Slugs.normalize("Ça marche --- très bien")).isEqualTo("ca-marche-tres-bien");
		assertThat(Slugs.normalize("Straße & Œuvre")).isEqualTo("strasse-oeuvre");
		assertThat(Slugs.normalize("---")).isEmpty();
		assertThat(Slugs.normalize(null)).isEmpty();
	}

	@Test
	void validAndReserved() {
		assertThat(Slugs.isValid("valet-eureka")).isTrue();
		assertThat(Slugs.isValid("ab")).isFalse();
		assertThat(Slugs.isValid("a".repeat(81))).isFalse();
		assertThat(Slugs.isValid("a".repeat(80))).isTrue();
		assertThat(Slugs.isValid("a--b")).isFalse();
		assertThat(Slugs.isValid("-ab")).isFalse();
		assertThat(Slugs.isValid("Abc")).isFalse();
		assertThat(Slugs.isReserved("admin")).isTrue();
		assertThat(Slugs.isReserved("valet")).isFalse();
	}

	@Test
	void namesGiveUniqueSlugsLikeTheMigration() {
		Set<String> used = new HashSet<>();
		List<String> names = List.of("Ourika Valley", "ourika  valley!", "OURIKA VALLEY", "A", "", "Admin",
				"x".repeat(100));
		List<String> slugs = new java.util.ArrayList<>();
		for (String name : names) {
			String slug = Slugs.fromName(name, used::contains);
			used.add(slug);
			slugs.add(slug);
		}
		assertThat(slugs).containsExactly("ourika-valley", "ourika-valley-2", "ourika-valley-3", "product-a",
				"product-2", "admin-2", "x".repeat(80)); // "product" is a reserved word
		slugs.forEach((slug) -> assertThat(Slugs.isValid(slug)).as(slug).isTrue());
		// A long name that is taken: cut so the number fits in 80.
		assertThat(Slugs.fromName("x".repeat(100), used::contains)).isEqualTo("x".repeat(78) + "-2");
	}

}
