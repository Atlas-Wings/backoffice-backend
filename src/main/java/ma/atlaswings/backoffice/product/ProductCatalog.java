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

	/** The one price of an option in travelers mode (V42). */
	public static final String TRAVELER = "traveler";

	/** The people types an option can price (V42), in display order, with their default ages. */
	public static final List<PeopleTypeDef> OPTION_PEOPLE_TYPES = List.of(new PeopleTypeDef("adult", "Adult", 18, 64, false),
			new PeopleTypeDef("senior", "Senior", 65, 99, false), new PeopleTypeDef("youth", "Youth", 13, 17, false),
			new PeopleTypeDef("child", "Child", 4, 12, false), new PeopleTypeDef("infant", "Infant", 0, 3, true));

	static final PeopleTypeDef TRAVELER_DEF = new PeopleTypeDef(TRAVELER, "Traveler", 0, 99, false);

	/**
	 * Trust signals in display order: the owner's 9 (2026-12-11). licensed_driver, air_conditioned and
	 * small_group were removed by the owner (V37 dropped them from products). Never rename a code.
	 */
	public static final List<TrustSignalDef> TRUST_SIGNALS = List.of(
			new TrustSignalDef("private_licensed", "Private & Licensed",
					"Atlas Wings licensed private tours, no shared vehicles."),
			new TrustSignalDef("local_guide", "Licensed Tour Guide",
					"Certified local experts for safe, authentic tours."),
			new TrustSignalDef("vetted_vendors", "Vetted Vendors", "Carefully selected, trusted local partners."),
			new TrustSignalDef("instant_confirmation", "Instant Confirmation", "Confirmed instantly after booking."),
			new TrustSignalDef("reserve_pay_later", "Reserve now & pay later", "Book your spot, pay on arrival."),
			new TrustSignalDef("no_hidden_fees", "No Hidden Fees", "Transparent pricing, no extra charges."),
			new TrustSignalDef("free_cancellation", "Free Cancellation", "Flexible cancellation policy."),
			new TrustSignalDef("kosher_certified", "Kosher Certified",
					"Dedicated kosher programme \u2014 certified ingredients"),
			new TrustSignalDef("hotel_pickup", "Door-to-Door",
					"Pickup and drop-off at your Marrakech hotel or riad."));

	/** "Other": a free name, no item list. */
	public static final String PERK_OTHER = "other";

	/** Perk types and their items, in display order (design/perks). Codes are never shown; never rename one. */
	public static final List<PerkTypeDef> PERK_TYPES = List.of(
			new PerkTypeDef("food_drinks", "Food & drinks", List.of(new PerkItemDef("coffee_tea", "Coffee or tea"),
					new PerkItemDef("breakfast", "Breakfast"), new PerkItemDef("brunch", "Brunch"),
					new PerkItemDef("lunch", "Lunch"), new PerkItemDef("dinner", "Dinner"),
					new PerkItemDef("snacks", "Snacks"), new PerkItemDef("bottled_water", "Bottled water"))),
			new PerkTypeDef("accommodation", "Hotel & accommodation", List.of(new PerkItemDef("hotel_night", "Hotel night"),
					new PerkItemDef("riad_night", "Riad night"), new PerkItemDef("desert_camp_night", "Desert camp night"),
					new PerkItemDef("room_upgrade", "Room upgrade"))),
			new PerkTypeDef("transport", "Transportation & amenities", List.of(
					new PerkItemDef("ac_vehicle", "Air-conditioned vehicle"),
					new PerkItemDef("private_transport", "Private transportation"),
					new PerkItemDef("wifi_on_board", "Wi-Fi on board"),
					new PerkItemDef("luxury_transport", "Luxury transportation"))),
			new PerkTypeDef("experience", "Experience", List.of(new PerkItemDef("camel_ride", "Camel ride"),
					new PerkItemDef("quad", "Quad"), new PerkItemDef("buggy", "Buggy"))),
			new PerkTypeDef("fees", "Fees", List.of(new PerkItemDef("admission_fee", "Admission fee"),
					new PerkItemDef("entrance_fee", "Entrance fee"), new PerkItemDef("gratuities", "Gratuities"),
					new PerkItemDef("local_guide", "Local guide"))),
			new PerkTypeDef(PERK_OTHER, "Other", List.of()));

	/** Perk pricing: included (free, never adds), per person, per group. */
	public static final List<String> PERK_PRICINGS = List.of("included", "perPerson", "perGroup");

	public static Optional<PerkTypeDef> perkType(String code) {
		return PERK_TYPES.stream().filter((t) -> t.code().equals(code)).findFirst();
	}

	/** Free cancellation: off (null) or one of these, in hours before the start. */
	public static final List<Integer> FREE_CANCELLATION_HOURS = List.of(24, 48, 72);

	private ProductCatalog() {
	}

	public static Optional<PeopleTypeDef> peopleType(String code) {
		return PEOPLE_TYPES.stream().filter((type) -> type.code().equals(code)).findFirst();
	}

	public static Optional<PeopleTypeDef> optionPeopleType(String code) {
		return OPTION_PEOPLE_TYPES.stream().filter((type) -> type.code().equals(code)).findFirst();
	}

	/** Any known code: traveler, an option type, or a product type. */
	public static Optional<PeopleTypeDef> anyPeopleType(String code) {
		if (TRAVELER.equals(code)) {
			return Optional.of(TRAVELER_DEF);
		}
		return optionPeopleType(code).or(() -> peopleType(code));
	}

	/** Display order of price lines: traveler, adult, senior, youth, child, infant. */
	public static int peopleIndex(String code) {
		if (TRAVELER.equals(code)) {
			return 0;
		}
		for (int i = 0; i < OPTION_PEOPLE_TYPES.size(); i++) {
			if (OPTION_PEOPLE_TYPES.get(i).code().equals(code)) {
				return i + 1;
			}
		}
		return Integer.MAX_VALUE;
	}

	public static int peopleTypeIndex(String code) {
		for (int i = 0; i < PEOPLE_TYPES.size(); i++) {
			if (PEOPLE_TYPES.get(i).code().equals(code)) {
				return i;
			}
		}
		return Integer.MAX_VALUE;
	}

	/** The defs of these codes, in display order (unknown codes are left out). */
	public static List<TrustSignalDef> trustSignals(List<String> codes) {
		return TRUST_SIGNALS.stream().filter((def) -> codes != null && codes.contains(def.code())).toList();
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

	/** @param description one short line shown under the label */
	public record TrustSignalDef(String code, String label, String description) {
	}

	/** @param items empty for "other" (free name) */
	public record PerkTypeDef(String code, String label, List<PerkItemDef> items) {

		public Optional<PerkItemDef> item(String code) {
			return this.items.stream().filter((i) -> i.code().equals(code)).findFirst();
		}

	}

	public record PerkItemDef(String code, String label) {
	}

}
