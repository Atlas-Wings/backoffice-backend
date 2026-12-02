package ma.atlaswings.backoffice.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DevicesTests {

	@Test
	void namesCommonBrowsers() {
		assertThat(Devices.describe("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
				+ "Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0")).isEqualTo("Edge on Windows");
		assertThat(Devices.describe("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like "
				+ "Gecko) Chrome/131.0.0.0 Safari/537.36")).isEqualTo("Chrome on macOS");
		assertThat(Devices.describe("Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 "
				+ "(KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1")).isEqualTo("Safari on iPhone");
		assertThat(Devices.describe("Mozilla/5.0 (Android 14; Mobile; rv:132.0) Gecko/132.0 Firefox/132.0"))
			.isEqualTo("Firefox on Android");
		assertThat(Devices.describe("curl/8.5.0")).isEqualTo("Browser");
		assertThat(Devices.describe(null)).isNull();
		assertThat(Devices.describe(" ")).isNull();
	}

}
