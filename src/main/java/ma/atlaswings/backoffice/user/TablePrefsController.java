package ma.atlaswings.backoffice.user;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.common.ApiError;
import ma.atlaswings.backoffice.common.ApiException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The logged-in user's own table settings (every role), per table. Always the session
 * user: no user id in the path. Cosmetic, so not in the action log.
 */
@Tag(name = "Me", description = "The logged-in user's own profile (every role).")
@RestController
public class TablePrefsController {

	/** Most tables one user can have settings for (the ids are free, so cap the rows). */
	static final int MAX_TABLES_PER_USER = 50;

	private final JdbcTemplate jdbc;

	private final JsonMapper json;

	private final UserRepository users;

	private final Clock clock;

	public TablePrefsController(JdbcTemplate jdbc, JsonMapper json, UserRepository users, Clock clock) {
		this.jdbc = jdbc;
		this.json = json;
		this.users = users;
		this.clock = clock;
	}

	@Operation(summary = "My settings for one table", description = "Empty lists when nothing is saved.")
	@ApiResponse(responseCode = "400", description = "invalid_table_prefs (bad table id)",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@GetMapping("/api/me/table-prefs/{tableId}")
	@Transactional(readOnly = true)
	public TablePrefs get(@AuthenticationPrincipal AuthUser principal, @PathVariable String tableId) {
		UUID userId = currentUserId(principal);
		TablePrefs.checkTableId(tableId);
		return this.jdbc
			.query("SELECT column_order::text, hidden::text FROM user_table_prefs WHERE user_id = ? AND table_id = ?",
					(row, n) -> new TablePrefs(TablePrefs.CURRENT_VERSION, list(row.getString(1)),
							list(row.getString(2))),
					userId, tableId)
			.stream()
			.findFirst()
			.orElseGet(TablePrefs::empty);
	}

	@Operation(summary = "Save my settings for one table",
			description = "Replaces what is saved. Body: version 1, order and hidden (lists of column ids: "
					+ "a-z, 0-9 and -, max 40 characters, max 30 per list, no repeats). Two empty lists reset "
					+ "the table (same as DELETE).")
	@ApiResponse(responseCode = "200", description = "Saved; returns the saved settings")
	@ApiResponse(responseCode = "400", description = "invalid_table_prefs, with one reason per problem; "
			+ "too_many_tables over " + MAX_TABLES_PER_USER + " tables",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PutMapping("/api/me/table-prefs/{tableId}")
	@Transactional
	public TablePrefs put(@AuthenticationPrincipal AuthUser principal, @PathVariable String tableId,
			@RequestBody(required = false) @Schema(implementation = TablePrefs.class) JsonNode body) {
		UUID userId = currentUserId(principal);
		TablePrefs.checkTableId(tableId);
		TablePrefs prefs = TablePrefs.fromRequest(body);
		if (prefs.resetsTheTable()) {
			delete(userId, tableId);
			return prefs;
		}
		Integer others = this.jdbc.queryForObject(
				"SELECT count(*) FROM user_table_prefs WHERE user_id = ? AND table_id <> ?", Integer.class, userId,
				tableId);
		if (others != null && others >= MAX_TABLES_PER_USER) {
			throw ApiException.badRequest("too_many_tables", "Too many saved tables",
					List.of("at most " + MAX_TABLES_PER_USER + " tables"));
		}
		this.jdbc.update("""
				INSERT INTO user_table_prefs (user_id, table_id, column_order, hidden, updated_at)
				VALUES (?, ?, ?::jsonb, ?::jsonb, ?)
				ON CONFLICT (user_id, table_id)
				DO UPDATE SET column_order = EXCLUDED.column_order, hidden = EXCLUDED.hidden,
				              updated_at = EXCLUDED.updated_at""", userId, tableId,
				this.json.writeValueAsString(prefs.order()), this.json.writeValueAsString(prefs.hidden()),
				Timestamp.from(this.clock.instant()));
		return prefs;
	}

	@Operation(summary = "Reset my settings for one table", description = "Back to the table's defaults.")
	@ApiResponse(responseCode = "204", description = "Reset (also when nothing was saved)")
	@DeleteMapping("/api/me/table-prefs/{tableId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Transactional
	public void reset(@AuthenticationPrincipal AuthUser principal, @PathVariable String tableId) {
		UUID userId = currentUserId(principal);
		delete(userId, TablePrefs.checkTableId(tableId));
	}

	private void delete(UUID userId, String tableId) {
		this.jdbc.update("DELETE FROM user_table_prefs WHERE user_id = ? AND table_id = ?", userId, tableId);
	}

	private List<String> list(String jsonArray) {
		return List.of(this.json.readValue(jsonArray, String[].class));
	}

	private UUID currentUserId(AuthUser principal) {
		return this.users.findById(principal.id())
			.filter(User::canLogIn)
			.map(User::getId)
			.orElseThrow(ApiException::unauthorized);
	}

}
