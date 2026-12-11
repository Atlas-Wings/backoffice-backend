package ma.atlaswings.backoffice.product;

import java.util.Objects;
import java.util.UUID;

import ma.atlaswings.backoffice.product.ProductRequest.Capacity;
import ma.atlaswings.backoffice.product.ProductRequest.Option;
import ma.atlaswings.backoffice.product.ProductRequest.OptionDropoff;
import ma.atlaswings.backoffice.product.ProductRequest.OptionGuide;

/** What an option has when a part is missing (stored before V33): no guide, no drop-off, the product's capacity. */
public final class OptionDefaults {

	private OptionDefaults() {
	}

	public static OptionGuide guide(OptionGuide guide) {
		return (guide == null || guide.provided() == null) ? ProductRules.NO_GUIDE : guide;
	}

	public static OptionDropoff dropoff(OptionDropoff dropoff) {
		return (dropoff == null || dropoff.mode() == null) ? ProductRules.NO_DROPOFF : dropoff;
	}

	/** The option's capacity, else the product's. */
	public static Capacity capacity(ProductRequest product, Option option) {
		return (option != null && option.capacity() != null) ? option.capacity() : product.capacity();
	}

	/** The option with this id, or null. */
	public static Option option(ProductRequest product, UUID optionId) {
		if (optionId == null) {
			return null;
		}
		return product.options().stream().filter((o) -> Objects.equals(o.id(), optionId)).findFirst().orElse(null);
	}

	/** A guide the customer may add for a price (provided, not included). */
	public static boolean guideForSale(Option option) {
		OptionGuide guide = (option != null) ? guide(option.guide()) : ProductRules.NO_GUIDE;
		return Boolean.TRUE.equals(guide.provided()) && Boolean.FALSE.equals(guide.included());
	}

}
