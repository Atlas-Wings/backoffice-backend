package ma.atlaswings.backoffice.configuration.logo;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** DNS lookup, replaceable in tests. */
@FunctionalInterface
public interface HostResolver {

	InetAddress[] resolve(String host) throws UnknownHostException;

	static HostResolver system() {
		return InetAddress::getAllByName;
	}

}
