package ma.atlaswings.backoffice.user;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.criteria.Predicate;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.auth.InvitationTokens;
import ma.atlaswings.backoffice.auth.UserSessions;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.common.Emails;
import ma.atlaswings.backoffice.common.PageResponse;
import ma.atlaswings.backoffice.mail.AuthMails;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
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

	public UserAdminService(UserRepository users, InvitationTokens invitationTokens, AuthMails mails,
			UserSessions sessions, AuditLog auditLog, Clock clock) {
		this.auditLog = auditLog;
		this.users = users;
		this.invitationTokens = invitationTokens;
		this.mails = mails;
		this.sessions = sessions;
		this.clock = clock;
	}

	/**
	 * Owner: every user. Manager: FLEET users only (a role filter cannot widen this).
	 * Sorted by display name, then email.
	 */
	@Transactional(readOnly = true)
	public PageResponse<UserResponse> list(UUID actorId, Role role, UserStatus status, String query, int page,
			int size) {
		User actor = actor(actorId);
		Specification<User> filter = (root, cq, cb) -> {
			List<Predicate> where = new ArrayList<>();
			if (actor.getRole() == Role.MANAGER) {
				where.add(cb.equal(root.get("role"), Role.FLEET));
			}
			if (role != null) {
				where.add(cb.equal(root.get("role"), role));
			}
			if (status != null) {
				where.add(switch (status) {
					case DISABLED -> cb.isFalse(root.get("enabled"));
					case INVITED -> cb.and(cb.isTrue(root.get("enabled")), cb.isNull(root.get("activatedAt")));
					case ACTIVE -> cb.and(cb.isTrue(root.get("enabled")), cb.isNotNull(root.get("activatedAt")));
				});
			}
			if (query != null && !query.isBlank()) {
				String like = "%" + query.trim().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%")
					.replace("_", "\\_") + "%";
				where.add(cb.or(cb.like(cb.lower(root.get("displayName")), like, '\\'),
						cb.like(root.get("email"), like, '\\')));
			}
			return cb.and(where.toArray(Predicate[]::new));
		};
		PageRequest request = PageRequest.of(Math.max(0, page), Math.clamp(size, 1, MAX_PAGE_SIZE),
				Sort.by(Sort.Order.asc("displayName").ignoreCase(), Sort.Order.asc("email")));
		if (actor.getRole() == Role.FLEET) {
			throw forbidden();
		}
		return PageResponse.of(this.users.findAll(filter, request), UserResponse::from);
	}

	@Transactional(readOnly = true)
	public UserResponse get(UUID actorId, UUID id) {
		return UserResponse.from(visible(actor(actorId), id));
	}

	/**
	 * @throws ApiException 403 {@code forbidden} (role not allowed), 409
	 * {@code email_taken}, 400 {@code invalid_fleet_type}
	 */
	@Transactional
	public UserResponse invite(UUID actorId, String email, String displayName, Role role, FleetType fleetType) {
		User actor = actor(actorId);
		if (!UserAccess.canInvite(actor, role)) {
			throw forbidden();
		}
		checkFleetType(role, fleetType);
		String normalized = Emails.normalize(email);
		if (this.users.existsByEmail(normalized)) {
			throw new ApiException(HttpStatus.CONFLICT, "email_taken", "A user with this email already exists");
		}
		User user = this.users.save(User.invite(normalized, displayName.trim(), role, fleetType, actor, now()));
		this.auditLog.record(AuditAction.USER_INVITED, actor.getId(), AuditLog.TARGET_USER, user.getId(), null,
				userValues(user));
		this.mails.sendInvite(user.getEmail(), user.getDisplayName(), actor.getDisplayName(),
				this.invitationTokens.issue(user));
		return UserResponse.from(user);
	}

	/** New link by email; the old link stops working. @throws ApiException 409 {@code not_pending} */
	@Transactional
	public void resendInvite(UUID actorId, UUID id) {
		User actor = actor(actorId);
		User user = manageable(actor, id);
		requirePending(user);
		user.renewInvite(now());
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
		return UserResponse.from(user);
	}

	@Transactional
	public UserResponse enable(UUID actorId, UUID id) {
		User user = manageable(actor(actorId), id);
		user.setEnabled(true, now());
		this.auditLog.record(AuditAction.USER_ENABLED, actorId, AuditLog.TARGET_USER, user.getId(),
				Map.of("enabled", false), Map.of("enabled", true));
		return UserResponse.from(user);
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
		user.changeRole(role, fleetType, now());
		this.auditLog.record(AuditAction.ROLE_CHANGED, actorId, AuditLog.TARGET_USER, user.getId(), before,
				roleValues(role, fleetType));
		this.sessions.invalidateAll(user.getId());
		return UserResponse.from(user);
	}

	private static Map<String, Object> userValues(User user) {
		Map<String, Object> values = new LinkedHashMap<>();
		values.put("email", user.getEmail());
		values.put("displayName", user.getDisplayName());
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
