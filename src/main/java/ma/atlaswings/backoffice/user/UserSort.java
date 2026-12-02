package ma.atlaswings.backoffice.user;

/** Sort of the Users table. In the API: name, role, status, lastLogin, joined. */
public enum UserSort {

	/** Display name A to Z, then email. */
	NAME("name"),
	/** Owner, Manager, Fleet (then by fleet type). */
	ROLE("role"),
	/** Active, Invited, Invite expired, Disabled. */
	STATUS("status"),
	/** Last login, oldest first ascending; never logged in is always last. */
	LAST_LOGIN("lastLogin"),
	/** When the row was created (first invite, or the bootstrap Owner). */
	JOINED("joined");

	private final String apiName;

	UserSort(String apiName) {
		this.apiName = apiName;
	}

	public String apiName() {
		return this.apiName;
	}

	/** @return null if unknown */
	public static UserSort fromApiName(String name) {
		for (UserSort sort : values()) {
			if (sort.apiName.equals(name)) {
				return sort;
			}
		}
		return null;
	}

}
