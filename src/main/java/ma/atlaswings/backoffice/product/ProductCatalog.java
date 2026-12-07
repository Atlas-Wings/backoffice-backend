package ma.atlaswings.backoffice.product;

import java.util.List;
import java.util.Optional;

/**
 * The server lists of the product page (owner, model v2): the people types a product can turn on,
 * and the trust signals it can show. Add an entry here to grow a list; never rename or remove a
 * code, products store them.
 */
public final class ProductCatalog {

	/** People types in display order. Ages are the defaults for a new product. */
	public static final List<PeopleTypeDef> PEOPLE_TYPES = List.of(new PeopleTypeDef("adult", "Adult", 18, 99, false),
			new PeopleTypeDef("child", "Child", 10, 17, false), new PeopleTypeDef("infant", "Infant", 0, 9, true));

	/** The type the list price ("from") is taken from. */
	public static final String ADULT = "adult";

	/** Trust signals in display order. Labels are placeholders until the art director's list. */
	public static final List<TrustSignalDef> TRUST_SIGNALS = List.of(
			new TrustSignalDef("licensed_driver", "Licensed driver"),
			new TrustSignalDef("air_conditioned", "Air-conditioned vehicle"),
			new TrustSignalDef("instant_confirmation", "Instant confirmation"),
			new TrustSignalDef("local_guide", "Local guide"), new TrustSignalDef("small_group", "Small group"),
			new TrustSignalDef("hotel_pickup", "Hotel pickup"));

	/** Free cancellation: off (null) or one of these, in hours before the start. */
	public static final List<Integer> FREE_CANCELLATION_HOURS = List.of(24, 48, 72);

	private ProductCatalog() {
	}

	public static Optional<PeopleTypeDef> peopleType(String code) {
		return PEOPLE_TYPES.stream().filter((type) -> type.code().equals(code)).findFirst();
	}

	public static int peopleTypeIndex(String code) {
		for (int i = 0; i < PEOPLE_TYPES.size(); i++) {
			if (PEOPLE_TYPES.get(i).code().equals(code)) {
				return i;
			}
		}
		return Integer.MAX_VALUE;
	}

	public static int trustSignalIndex(String code) {
		for (int i = 0; i < TRUST_SIGNALS.size(); i++) {
			if (TRUST_SIGNALS.get(i).code().equals(code)) {
				return i;
			}
		}
		return -1;
	}

	/** @param infant counts in seats only when the form settings say infants count */
	public record PeopleTypeDef(String code, String label, int minAge, int maxAge, boolean infant) {
	}

	public record TrustSignalDef(String code, String label) {
	}

}
