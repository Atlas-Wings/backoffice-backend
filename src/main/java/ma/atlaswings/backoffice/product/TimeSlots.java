package ma.atlaswings.backoffice.product;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import ma.atlaswings.backoffice.configuration.FormSettingsService.FormSettings;

/**
 * The booking time slots of Form settings (dates.firstSlot / lastSlot / slotStepMinutes) applied to the products'
 * options. A start time (fixed, or made by a repeating window) must be inside [firstSlot, lastSlot] and on the grid
 * firstSlot + n × step; an open-hours window's from and to must be inside the range. "Whole day" = 00:00 to 23:45.
 */
public final class TimeSlots {

	private TimeSlots() {
	}

	/** The times an option uses: its start times, and the from/to of its open-hours windows. */
	public record Used(List<String> startTimes, List<String> windowTimes) {
	}

	public static Used used(ProductRequest.Option option) {
		ProductRequest.OptionSchedule schedule = option.schedule();
		List<String> starts = (schedule != null) ? ProductRules.generated(schedule)
				: (option.startTimes() != null) ? option.startTimes() : List.of();
		List<String> windows = new ArrayList<>();
		if (schedule != null && "open".equals(schedule.mode()) && schedule.windows() != null) {
			for (ProductRequest.TimeWindow w : schedule.windows()) {
				windows.add(w.from());
				// A window that ends the next day (18:00–03:00): its end is not a time of this day's range.
				if (w.to().compareTo(w.from()) > 0) {
					windows.add(w.to());
				}
			}
		}
		return new Used(starts, windows);
	}

	/** A start time that does not fit the slots. */
	public static boolean startOutside(String time, FormSettings.Dates d) {
		if (!inRange(time, d)) {
			return true;
		}
		return (minutes(time) - minutes(d.firstSlot())) % d.slotStepMinutes() != 0;
	}

	public static boolean windowOutside(String time, FormSettings.Dates d) {
		return !inRange(time, d);
	}

	private static boolean inRange(String time, FormSettings.Dates d) {
		return time != null && time.length() == 5 && time.compareTo(d.firstSlot()) >= 0
				&& time.compareTo(d.lastSlot()) <= 0;
	}

	/** The option's times that do not fit (start times and window times), sorted, each once. */
	public static List<String> outside(ProductRequest.Option option, FormSettings.Dates d) {
		Used used = used(option);
		TreeSet<String> out = new TreeSet<>();
		used.startTimes().stream().filter((t) -> startOutside(t, d)).forEach(out::add);
		used.windowTimes().stream().filter((t) -> windowOutside(t, d)).forEach(out::add);
		return List.copyOf(out);
	}

	private static int minutes(String hhmm) {
		return Integer.parseInt(hhmm.substring(0, 2)) * 60 + Integer.parseInt(hhmm.substring(3, 5));
	}

	public static String describe(FormSettings.Dates d) {
		return d.firstSlot() + "–" + d.lastSlot() + " every " + d.slotStepMinutes() + " min";
	}

	/**
	 * Product save: one reason per option with new or changed times that do not fit. A time the same option (same
	 * id) already had is kept, so products saved before the rule are never blocked.
	 * @param before the stored options (empty for a new product)
	 */
	public static List<String> problems(List<ProductRequest.Option> options, Map<UUID, ProductRequest.Option> before,
			FormSettings.Dates d) {
		List<String> reasons = new ArrayList<>();
		for (int i = 0; i < options.size(); i++) {
			ProductRequest.Option option = options.get(i);
			ProductRequest.Option old = (option.id() != null) ? before.get(option.id()) : null;
			Set<String> oldStarts = new HashSet<>();
			Set<String> oldWindows = new HashSet<>();
			if (old != null) {
				Used u = used(old);
				oldStarts.addAll(u.startTimes());
				oldWindows.addAll(u.windowTimes());
			}
			Used u = used(option);
			TreeSet<String> badStarts = new TreeSet<>();
			for (String t : u.startTimes()) {
				if (!oldStarts.contains(t) && startOutside(t, d)) {
					badStarts.add(t);
				}
			}
			TreeSet<String> badWindows = new TreeSet<>();
			for (String t : u.windowTimes()) {
				if (!oldWindows.contains(t) && windowOutside(t, d)) {
					badWindows.add(t);
				}
			}
			String at = "options[" + i + "]";
			if (!badStarts.isEmpty()) {
				reasons.add(at + ".startTimes: " + String.join(", ", badStarts) + ((badStarts.size() > 1) ? " are" : " is")
						+ " outside the booking time slots " + describe(d));
			}
			if (!badWindows.isEmpty()) {
				reasons.add(at + ".schedule.windows: " + String.join(", ", badWindows)
						+ ((badWindows.size() > 1) ? " are" : " is") + " outside the booking time slots "
						+ d.firstSlot() + "–" + d.lastSlot());
			}
		}
		return reasons;
	}

}
