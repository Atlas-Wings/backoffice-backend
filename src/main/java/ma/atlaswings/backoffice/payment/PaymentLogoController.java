package ma.atlaswings.backoffice.payment;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.configuration.BrandController;
import ma.atlaswings.backoffice.configuration.BrandService;
import ma.atlaswings.backoffice.configuration.logo.LiveLogos;
import ma.atlaswings.backoffice.permission.RequiresPermission;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * The payment providers' logos for the booking payments (batch 16b): fetched live from their websites like a brand's
 * website logo (kept in memory 12 h, nothing stored). 404 logo_not_found: show an icon (cash has no website logo).
 */
@Tag(name = "Bookings")
@RestController
public class PaymentLogoController {

	/** The providers with a website logo. Add one here. */
	static final Map<String, String> SITES = Map.of("google-pay", "https://pay.google.com", "apple-pay",
			"https://www.apple.com/apple-pay/", "stripe", "https://stripe.com", "paypal", "https://www.paypal.com");

	private final LiveLogos logos;

	public PaymentLogoController(LiveLogos logos) {
		this.logos = logos;
	}

	@Operation(summary = "A payment provider's logo", description = "google-pay, apple-pay, stripe, paypal or cash. Fetched live from the "
			+ "provider's website (12 h in memory). 404 logo_not_found (cash, or none found): show an icon.")
	@RequiresPermission("bookings.view")
	@GetMapping("/api/payment-methods/{provider}/logo")
	public ResponseEntity<byte[]> logo(@PathVariable String provider) {
		String site = SITES.get(provider);
		if (site == null) {
			throw notFound();
		}
		UUID key = UUID.nameUUIDFromBytes(("payment-provider:" + provider).getBytes(StandardCharsets.UTF_8));
		return this.logos.get(key, site)
			.map((l) -> BrandController.image(new BrandService.ShownLogo(l.contentType(), l.bytes(), "website"), false))
			.orElseThrow(PaymentLogoController::notFound);
	}

	private static ApiException notFound() {
		return new ApiException(HttpStatus.NOT_FOUND, "logo_not_found", "No logo");
	}

}
