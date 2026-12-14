package ma.atlaswings.backoffice.user;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.criteria.Predicate;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.auth.InvitationTokens;
import ma.atlaswings.backoffice.auth.PasswordResetTokens;
import ma.atlaswings.backoffice.auth.UserSessions;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.common.Emails;
import ma.atlaswings.backoffice.common.PageResponse;
import ma.atlaswings.backoffice.common.Phones;
import ma.atlaswings.backoffice.mail.AuthMails;
import ma.atlaswings.backoffice.permission.PermissionService;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Invite, list, disable, enable and change the role of users. The rules are in
 * {@link UserAccess}. A user the actor may not see answers 404 (as if it did not exist).
 */
@Service
public class UserAdminService {

	public static final int MAX_PAGE_SIZE = 100;

	private final UserRepository users;

	private final InvitationTokens invitationTokens;

	private final AuthMails mails;

	private final UserSessions sessions;

	private final AuditLog auditLog;

	private final Clock clock;

	private final PermissionService permissions;

	private final PasswordResetTokens resetTokens;

	static final int DISPLAY_NAME_MAX = 80;

	private static final java.util.regex.Pattern EMAIL = java.util.regex.Pattern
		.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

	public UserAdminService(UserRepository users, InvitationTokens invitationTokens, AuthMails mails,
			UserSessions sessions, AuditLog auditLog, Clock clock, PermissionService permissions,
			PasswordResetTokens resetTokens) {
		this.resetTokens = resetTokens;
		this.permissions = permissions;
		this.auditLog = auditLog;
		this.users = users;
		this.invitationTokens = invitationTokens;
		this.mails = mails;
		this.sessions = sessions;
		this.clock = clock;
	}

	/**
	 * The Users table: users and invites together. Owner: every user. Manager: FLEET users
	 * only (a role filter cannot widen this).
	 * @param statuses any of these (empty = all)
	 * @param sort name (default), role, status, lastLogin or joined
	 * @param descending false = A to Z, oldest first, etc.
	 * @return the page, and the counts per status for the same search and role (the
	 * status filter is not applied to the counts)
	 */
	@Transactional(readOnly = true)
	public UserListResponse list(UUID actorId, Role role, Collection<UserStatus> statuses, String query,
			UserSort sort, boolean descending, int page, int size) {
		User actor = actor(actorId);
		if (actor.getRole() == Role.FLEET) {
			throw forbidden();
		}
		Instant now = now();
		Specification<User> scope = scope(actor, role, query);
		Specification<User> filter = scope.and(anyStatus(statuses, now))
			.and(UserListOrder.of((sort != null) ? sort : UserSort.NAME, descending, now));
		PageRequest request = PageRequest.of(Math.max(0, page), Math.clamp(size, 1, MAX_PAGE_SIZE));
		PageResponse<UserResponse> result = PageResponse.of(this.users.findAll(filter, request),
				(user) -> UserResponse.from(user, now));
		Map<UserStatus, Long> counts = new EnumMap<>(UserStatus.class);
		for (UserStatus status : UserStatus.values()) {
			counts.put(status, this.users.count(scope.and(anyStatus(List.of(status), now))));
		}
		return new UserListResponse(result.items(), result.page(), result.size(), result.totalItems(),
				result.totalPages(), counts);
	}

	/** Who the actor may see, the role filter and the search on name or email. */
	private static Specification<User> scope(User actor, Role role, String query) {
		return (root, cq, cb) -> {
			List<Predicate> where = new ArrayList<>();
			if (actor.getRole() == Role.MANAGER) {
				where.add(cb.equal(root.get("role"), Role.FLEET));
			}
			if (role != null) {
				where.add(cb.equal(root.get("role"), role));
			}
			if (query != null && !query.isBlank()) {
				String like = "%" + query.trim().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%")
					.replace("_", "\\_") + "%";
				where.add(cb.or(cb.like(cb.lower(root.get("displayName")), like, '\\'),
						cb.like(root.get("email"), like, '\\')));
			}
			return cb.and(where.toArray(Predicate[]::new));
		};
	}

	/** Same rules as {@link User#status(Instant)}. */
	private static Specification<User> anyStatus(Collection<UserStatus> statuses, Instant now) {
		return (root, cq, cb) -> {
			if (statuses == null || statuses.isEmpty()) {
				return cb.conjunction();
			}
			List<Predicate> any = new ArrayList<>();
			for (UserStatus status : EnumSet.copyOf(statuses)) {
				Predicate enabled = cb.isTrue(root.get("enabled"));
				Predicate pending = cb.isNull(root.get("activatedAt"));
				Predicate expired = cb.lessThanOrEqualTo(root.get("inviteExpiresAt"), now);
				any.add(switch (status) {
					case DISABLED -> cb.isFalse(root.get("enabled"));
					case ACTIVE -> cb.and(enabled, cb.isNotNull(root.get("activatedAt")));
					case INVITED -> cb.and(enabled, pending,
							cb.or(cb.isNull(root.get("inviteExpiresAt")), cb.greaterThan(root.get("inviteExpiresAt"), now)));
					case INVITE_EXPIRED -> cb.and(enabled, pending, expired);
				});
			}
			return cb.or(any.toArray(Predicate[]::new));
		};
	}

	@Transactional(readOnly = true)
	public UserResponse get(UUID actorId, UUID id) {
		return UserResponse.from(visible(actor(actorId), id), now());
	}

	/**
	 * @param twoFactorRequired OWNER only, null = false
	 * @param passwordResetAllowed OWNER only, null = true
	 * @param phone optional, normalised (see {@link Phones}); 400 {@code invalid_phone}
	 * @throws ApiException 403 {@code forbidden} (role not allowed, or a MANAGER changed an
	 * OWNER-only setting), 409 {@code email_taken}, 400 {@code invalid_fleet_type}
	 */
	@Transactional
	public UserResponse invite(UUID actorId, String email, String displayName, Role role, FleetType fleetType,
			Boolean twoFactorRequired, Boolean passwordResetAllowed, String phone, List<String> permissions) {
		User actor = actor(actorId);
		if (!UserAccess.canInvite(actor, role)) {
			throw forbidden();
		}
		if (permissions != null && role != Role.MANAGER) {
			throw ApiException.badRequest("invalid_permissions", "The permissions are not valid",
					List.of("permissions: only for a MANAGER"));
		}
		if (permissions != null) {
			PermissionService.checked(permissions);
		}
		boolean requireTwoFactor = Boolean.TRUE.equals(twoFactorRequired);
		boolean allowPasswordReset = !Boolean.FALSE.equals(passwordResetAllowed);
		// Only the OWNER may change these from their defaults.
		if (actor.getRole() != Role.OWNER && (requireTwoFactor || !allowPasswordReset)) {
			throw forbidden();
		}
		checkFleetType(role, fleetType);
		String normalized = Emails.normalize(email);
		String normalizedPhone = Phones.normalize(phone);
		if (this.users.existsByEmail(normalized)) {
			throw new ApiException(HttpStatus.CONFLICT, "email_taken", "A user with this email already exists");
		}
		User invited = User.invite(normalized, displayName.trim(), role, fleetType, actor, now());
		invited.setTwoFactorRequired(requireTwoFactor, now());
		invited.setPasswordResetAllowed(allowPasswordReset, now());
		invited.setPhone(normalizedPhone, now());
		User user = this.users.save(invited);
		Map<String, Object> values = userValues(user);
		values.put("twoFactorRequired", requireTwoFactor);
		values.put("passwordResetAllowed", allowPasswordReset);
		this.auditLog.record(AuditAction.USER_INVITED, actor.getId(), AuditLog.TARGET_USER, user.getId(), null, values);
		if (role == Role.MANAGER) {
			// The invite's tick boxes, or the default set (= what managers could always do).
			this.users.flush();
			this.permissions.setForNewManager(actor.getId(), user.getId(), permissions);
		}
		this.mails.sendInvite(user.getEmail(), user.getDisplayName(), actor.getDisplayName(),
				this.invitationTokens.issue(user));
		return UserResponse.from(user, now());
	}

	/** New link by email; the old link stops working. @throws ApiException 409 {@code not_pending} */
	@Transactional
	public void resendInvite(UUID actorId, UUID id) {
		User actor = actor(actorId);
		User user = manageable(actor, id);
		requirePending(user);
		this.auditLog.record(AuditAction.INVITE_RESENT, actor.getId(), AuditLog.TARGET_USER, user.getId(), null, null);
		this.mails.sendInvite(user.getEmail(), user.getDisplayName(), actor.getDisplayName(),
				this.invitationTokens.issue(user));
	}

	/**
	 * Cancels a pending invite: the link stops working and the never-used user row is
	 * removed (the email can be invited again). @throws ApiException 409 {@code not_pending}
	 */
	@Transactional
	public void cancelInvite(UUID actorId, UUID id) {
		User user = manageable(actor(actorId), id);
		requirePending(user);
		this.auditLog.record(AuditAction.INVITE_CANCELLED, actorId, AuditLog.TARGET_USER, user.getId(), userValues(user),
				null);
		this.invitationTokens.deleteAll(user);
		this.users.delete(user);
	}

	/** Never deletes. Ends all the user's sessions at once. */
	@Transactional
	public UserResponse disable(UUID actorId, UUID id) {
		User user = manageable(actor(actorId), id);
		user.setEnabled(false, now());
		this.sessions.invalidateAll(user.getId());
		this.auditLog.record(AuditAction.USER_DISABLED, actorId, AuditLog.TARGET_USER, user.getId(),
				Map.of("enabled", true), Map.of("enabled", false));
		return UserResponse.from(user, now());
	}

	@Transactional
	public UserResponse enable(UUID actorId, UUID id) {
		User user = manageable(actor(actorId), id);
		user.setEnabled(true, now());
		this.auditLog.record(AuditAction.USER_ENABLED, actorId, AuditLog.TARGET_USER, user.getId(),
				Map.of("enabled", false), Map.of("enabled", true));
		return UserResponse.from(user, now());
	}

	/**
	 * Owner only. Not on the OWNER, never to OWNER. Ends the user's sessions (their rights
	 * changed). @throws ApiException 403 {@code forbidden}, 400 {@code invalid_fleet_type}
	 */
	@Transactional
	public UserResponse changeRole(UUID actorId, UUID id, Role role, FleetType fleetType) {
		User actor = actor(actorId);
		User user = visible(actor, id);
		if (!UserAccess.canChangeRole(actor, user, role)) {
			throw forbidden();
		}
		checkFleetType(role, fleetType);
		Map<String, Object> before = roleValues(user.getRole(), user.getFleetType());
		Role oldRole = user.getRole();
		user.changeRole(role, fleetType, now());
		this.auditLog.record(AuditAction.ROLE_CHANGED, actorId, AuditLog.TARGET_USER, user.getId(), before,
				roleValues(role, fleetType));
		if (role == Role.MANAGER && oldRole != Role.MANAGER) {
			this.users.flush();
			this.permissions.setForNewManager(actorId, user.getId(), null);
		}
		else if (role != Role.MANAGER && oldRole == Role.MANAGER) {
			this.permissions.clear(user.getId());
		}
		this.sessions.invalidateAll(user.getId());
		return UserResponse.from(user, now());
	}

	/**
	 * Owner only (the controller checks the role): turns "forgot password" on or off for
	 * a user. Not on the actor's own account, so the OWNER cannot lock themself out of
	 * recovery. @throws ApiException 403 {@code forbidden}
	 */
	@Transactional
	public UserResponse setPasswordResetAllowed(UUID actorId, UUID id, boolean allowed) {
		User actor = actor(actorId);
		User user = visible(actor, id);
		if (actor.getRole() != Role.OWNER || actor.getId().equals(user.getId())) {
			throw forbidden();
		}
		boolean before = user.isPasswordResetAllowed();
		if (before != allowed) {
			user.setPasswordResetAllowed(allowed, now());
			this.auditLog.record(AuditAction.PASSWORD_RESET_ALLOWED_CHANGED, actorId, AuditLog.TARGET_USER,
					user.getId(), Map.of("allowed", before), Map.of("allowed", allowed));
		}
		return UserResponse.from(user, now());
	}

	/**
	 * Batch 7: the OWNER changes a user's display name and/or email (also their own). A new email signs
	 * the user out everywhere, ends their invite and reset links (they went to the old address) and sends
	 * a notice to the old and the new address (best effort).
	 * @throws ApiException 403 {@code forbidden}, 400 {@code invalid_profile}, 409 {@code email_taken}
	 */
	@Transactional
	public UserResponse updateProfile(UUID actorId, UUID id, String displayName, String email) {
		User actor = actor(actorId);
		if (actor.getRole() != Role.OWNER) {
			throw forbidden();
		}
		User user = visible(actor, id);
		List<String> reasons = new java.util.ArrayList<>();
		String name = null;
		if (displayName != null) {
			name = displayName.strip().replaceAll("\\s+", " ");
			if (name.isEmpty() || name.length() > DISPLAY_NAME_MAX) {
				reasons.add("displayName: 1 to " + DISPLAY_NAME_MAX + " characters");
			}
		}
		String address = null;
		if (email != null) {
			address = Emails.normalize(email);
			if (address == null || address.isEmpty() || address.length() > 320 || !EMAIL.matcher(address).matches()) {
				reasons.add("email: a valid email address");
			}
		}
		if (displayName == null && email == null) {
			reasons.add("body: give displayName and/or email");
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_profile", "The profile is not valid", reasons);
		}
		boolean nameChanged = name != null && !name.equals(user.getDisplayName());
		boolean emailChanged = address != null && !address.equals(user.getEmail());
		if (emailChanged && this.users.existsByEmail(address)) {
			throw new ApiException(HttpStatus.CONFLICT, "email_taken", "A user with this email already exists");
		}
		if (!nameChanged && !emailChanged) {
			return UserResponse.from(user, now());
		}
		Map<String, Object> before = new LinkedHashMap<>();
		Map<String, Object> after = new LinkedHashMap<>();
		String oldEmail = user.getEmail();
		if (nameChanged) {
			before.put("displayName", user.getDisplayName());
			after.put("displayName", name);
			user.setDisplayName(name, now());
		}
		if (emailChanged) {
			before.put("email", oldEmail);
			after.put("email", address);
			user.setEmail(address, now());
			// Their login name changed: sign them out; the old invite and reset links stop working.
			this.sessions.invalidateAll(user.getId());
			this.invitationTokens.deleteAll(user);
			this.resetTokens.deleteAll(user);
		}
		this.users.flush();
		this.auditLog.record(AuditAction.USER_PROFILE_CHANGED, actorId, AuditLog.TARGET_USER, user.getId(), before,
				after);
		if (emailChanged) {
			this.mails.sendEmailChanged(oldEmail, user.getDisplayName(), oldEmail, address);
			this.mails.sendEmailChanged(address, user.getDisplayName(), oldEmail, address);
		}
		return UserResponse.from(user, now());
	}

	private static Map<String, Object> userValues(User user) {
		Map<String, Object> values = new LinkedHashMap<>();
		values.put("email", user.getEmail());
		values.put("displayName", user.getDisplayName());
		values.put("phone", user.getPhone());
		values.putAll(roleValues(user.getRole(), user.getFleetType()));
		return values;
	}

	private static Map<String, Object> roleValues(Role role, FleetType fleetType) {
		Map<String, Object> values = new LinkedHashMap<>();
		values.put("role", role);
		values.put("fleetType", fleetType);
		return values;
	}

	private User actor(UUID actorId) {
		return this.users.findById(actorId).orElseThrow(ApiException::unauthorized);
	}

	/** @throws ApiException 404 if the actor may not see the user */
	private User visible(User actor, UUID id) {
		return this.users.findById(id)
			.filter((user) -> UserAccess.canSee(actor, user))
			.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "user_not_found", "User not found"));
	}

	/** @throws ApiException 404 if not visible, 403 if visible but not manageable */
	private User manageable(User actor, UUID id) {
		User user = visible(actor, id);
		if (!UserAccess.canManage(actor, user)) {
			throw forbidden();
		}
		return user;
	}

	private static void requirePending(User user) {
		if (!user.isPendingInvite()) {
			throw new ApiException(HttpStatus.CONFLICT, "not_pending", "This user already accepted the invite");
		}
	}

	private static void checkFleetType(Role role, FleetType fleetType) {
		if ((role == Role.FLEET) != (fleetType != null)) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_fleet_type",
					"fleetType (DRIVER or CAR) is required for FLEET and not allowed for other roles");
		}
	}

	private static ApiException forbidden() {
		return new ApiException(HttpStatus.FORBIDDEN, "forbidden", "You cannot do this");
	}

	private Instant now() {
		return this.clock.instant();
	}

}
