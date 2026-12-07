package ma.atlaswings.backoffice.booking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** BKG-29..31: every night at 00:05 (business time zone), and once at start-up (a missed night). */
@Component
public class BookingLockJob {

	private static final Logger log = LoggerFactory.getLogger(BookingLockJob.class);

	private final BookingService bookings;

	public BookingLockJob(BookingService bookings) {
		this.bookings = bookings;
	}

	@Scheduled(cron = "0 5 0 * * *", zone = "${app.time-zone}")
	public void nightly() {
		run();
	}

	@EventListener(ApplicationReadyEvent.class)
	public void atStartup() {
		run();
	}

	private void run() {
		int locked = this.bookings.lockPast();
		if (locked > 0) {
			log.info("Locked {} bookings after their trip date", locked);
		}
	}

}
