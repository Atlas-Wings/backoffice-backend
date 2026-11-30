package ma.atlaswings.backoffice.audit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import org.springframework.mock.web.MockHttpServletRequest;

class ClientIpTests {

	@Test
	void firstForwardedAddressIsTheClient() {
		MockHttpServletRequest request = request("10.0.0.5");
		request.addHeader("X-Forwarded-For", " 2001:db8::1 , 76.76.21.21, 10.0.0.2");
		assertThat(ClientIp.of(request)).isEqualTo(new ClientIp("2001:db8::1", "10.0.0.5"));
	}

	@Test
	void noOrBadHeaderUsesThePeer() {
		assertThat(ClientIp.of(request("10.0.0.5"))).isEqualTo(new ClientIp("10.0.0.5", "10.0.0.5"));
		MockHttpServletRequest bad = request("10.0.0.5");
		bad.addHeader("X-Forwarded-For", "<script>, 1.2.3.4");
		assertThat(ClientIp.of(bad)).isEqualTo(new ClientIp("10.0.0.5", "10.0.0.5"));
	}

	private static MockHttpServletRequest request(String peer) {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setRemoteAddr(peer);
		return request;
	}

}
