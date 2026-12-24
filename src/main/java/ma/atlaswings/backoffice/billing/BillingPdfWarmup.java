package ma.atlaswings.backoffice.billing;

import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The first PDF after a start used to take about 5 s: PDFBox scans the system fonts and builds its font cache the
 * first time it opens Helvetica, and the front end's proxy gave up ("socket hang up", a 500 once after each deploy).
 * Right after the start, one made-up receipt is rendered in the background, so the first real PDF is fast. Nothing
 * is stored or sent. app.billing.pdf-warmup=false turns it off.
 */
@Component
class BillingPdfWarmup {

	private static final Logger logger = LoggerFactory.getLogger(BillingPdfWarmup.class);

	private static final String SNAPSHOT = """
			{"source":"warmup","booking":{"reference":"AW-WARMUP"},"brand":null,
			 "customer":{"name":"Warm up","email":null,"phone":null},
			 "trip":{"product":"Warm up","option":null,"date":"2026-01-01","time":null,"people":[]},
			 "lines":[{"label":"Traveler × 1","detail":null,"amount":1}],
			 "total":1,"paid":0,"leftToPay":1,"currency":"EUR"}""";

	private final BillingPdf pdf;

	private final boolean enabled;

	BillingPdfWarmup(BillingPdf pdf, @Value("${app.billing.pdf-warmup:true}") boolean enabled) {
		this.pdf = pdf;
		this.enabled = enabled;
	}

	@EventListener(ApplicationReadyEvent.class)
	void warm() {
		if (!this.enabled) {
			return;
		}
		Thread.ofVirtual().name("billing-pdf-warmup").start(this::run);
	}

	/** One receipt and one invoice (both issuers' layouts). Never throws. */
	void run() {
		long start = System.nanoTime();
		try {
			for (String type : new String[] { Billing.RECEIPT, Billing.INVOICE }) {
				this.pdf.pdf(new Billing.Stored(UUID.randomUUID(), type, "WARMUP", Instant.now(),
						JsonMapper.builder().build().readTree(SNAPSHOT), "CONFIRMED"));
			}
			logger.info("Billing PDFs: ready ({} ms)", (System.nanoTime() - start) / 1_000_000);
		}
		catch (RuntimeException ex) {
			logger.warn("Billing PDFs: the warm-up failed ({}); the first PDF may be slow",
					ex.getClass().getSimpleName());
		}
	}

}
