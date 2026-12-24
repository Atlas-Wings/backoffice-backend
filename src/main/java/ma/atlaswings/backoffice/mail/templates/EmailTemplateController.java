package ma.atlaswings.backoffice.mail.templates;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.permission.RequiresPermission;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Email templates", description = "Batch 22: the owner's versions of the emails the system sends. OWNER "
		+ "only. Contract: design/batch-22/email-templates-contract.md.")
@RestController
@RequestMapping("/api/email-templates")
@PreAuthorize("hasRole('OWNER')")
public class EmailTemplateController {

	private final EmailTemplateService templates;

	public EmailTemplateController(EmailTemplateService templates) {
		this.templates = templates;
	}

	@Operation(summary = "Every email", description = "key, name, audience (customer | staff | user), trigger, "
			+ "customised, updatedAt, updatedBy.")
	@RequiresPermission(ownerOnly = true)
	@GetMapping
	public List<EmailTemplateService.Summary> list() {
		return this.templates.list();
	}

	@Operation(summary = "One email", description = "The default (today's email), the saved version or null, the "
			+ "variables and blocks, sample data. 404 email_template_not_found.")
	@RequiresPermission(ownerOnly = true)
	@GetMapping("/{key}")
	public EmailTemplateService.Details get(@PathVariable String key) {
		return this.templates.get(key);
	}

	@Operation(summary = "Save the owner's version", description = "{subject, html}. The HTML is cleaned (no "
			+ "scripts, event attributes, javascript: links). 400 invalid_template {reasons, allowed}.")
	@RequiresPermission(ownerOnly = true)
	@PutMapping("/{key}")
	public EmailTemplateService.Details save(@AuthenticationPrincipal AuthUser actor, @PathVariable String key,
			@RequestBody(required = false) EmailTemplateService.Content body) {
		return this.templates.save(actor.id(), key, body);
	}

	@Operation(summary = "Reset to the default", description = "204.")
	@RequiresPermission(ownerOnly = true)
	@DeleteMapping("/{key}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void reset(@AuthenticationPrincipal AuthUser actor, @PathVariable String key) {
		this.templates.reset(actor.id(), key);
	}

	@Operation(summary = "Preview", description = "{subject?, html?, bookingId?} → {subject, html, text}: the draft "
			+ "(or the saved version, else the default) with the sample data, or a booking's (receipt emails).")
	@RequiresPermission(ownerOnly = true)
	@PostMapping("/{key}/preview")
	public EmailTemplateService.Rendered preview(@PathVariable String key,
			@RequestBody(required = false) EmailTemplateService.PreviewRequest body) {
		return this.templates.preview(key, body);
	}

	@Operation(summary = "Send me a test", description = "The preview, sent to your own email (subject starts "
			+ "\"[Test] \"). 204.")
	@RequiresPermission(ownerOnly = true)
	@PostMapping("/{key}/test")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void test(@AuthenticationPrincipal AuthUser actor, @PathVariable String key,
			@RequestBody(required = false) EmailTemplateService.PreviewRequest body) {
		this.templates.test(actor.id(), key, body);
	}

	@ExceptionHandler(EmailTemplateService.InvalidTemplate.class)
	ResponseEntity<Map<String, Object>> invalid(EmailTemplateService.InvalidTemplate ex) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("code", "invalid_template");
		body.put("message", ex.getMessage());
		body.put("reasons", ex.reasons());
		body.put("allowed", ex.allowed());
		return ResponseEntity.badRequest().body(body);
	}

}
