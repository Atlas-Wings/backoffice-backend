package ma.atlaswings.backoffice.configuration;

import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.permission.RequiresPermission;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Configuration")
@RestController
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class TrackingLinkController {

	private final BrandService brands;

	private final ChannelService channels;

	public TrackingLinkController(BrandService brands, ChannelService channels) {
		this.brands = brands;
		this.channels = channels;
	}

	@Operation(summary = "Make a tracking link (CFG-14)",
			description = "Nothing is saved. https://{site}/{path}?utm_source={code}&utm_medium={code}"
					+ "&utm_campaign={campaign}&aw_brand={brand ID}. 400 validation_error, invalid_path or "
					+ "invalid_campaign; 404 brand_not_found or channel_not_found; 409 brand_inactive, "
					+ "channel_inactive or channel_built_in.")
	@RequiresPermission("channels.view")
	@GetMapping("/api/config/tracking-link")
	@Transactional(readOnly = true)
	public TrackingLinkResponse link(@RequestParam(required = false) UUID brandId,
			@RequestParam(required = false) UUID channelId, @RequestParam(required = false) String path,
			@RequestParam(required = false) String campaign) {
		if (brandId == null || channelId == null) {
			throw ConfigRules.invalid("brandId and channelId: required");
		}
		Brand brand = this.brands.find(brandId);
		Channel channel = this.channels.find(channelId);
		if (!brand.isActive()) {
			throw ConfigRules.conflict("brand_inactive", "This brand is inactive");
		}
		if (channel.isBuiltIn()) {
			throw ConfigRules.conflict("channel_built_in", channel.getName() + " has no tracking links");
		}
		if (!channel.isActive()) {
			throw ConfigRules.conflict("channel_inactive", "This channel is inactive");
		}
		String url = TrackingLinks.build(brand.getWebsiteUrl(), path, channel.getCode(), campaign, brand.getPublicId());
		return new TrackingLinkResponse(url,
				new TrackingLinkResponse.BrandPart(brand.getId(), brand.getPublicId(), brand.getName(),
						brand.getWebsiteUrl()),
				new TrackingLinkResponse.ChannelPart(channel.getId(), channel.getName(), channel.getCode()),
				TrackingLinks.normalizePath(path), TrackingLinks.normalizeCampaign(campaign));
	}

}
