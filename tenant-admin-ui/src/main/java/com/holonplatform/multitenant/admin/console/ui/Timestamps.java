package com.holonplatform.multitenant.admin.console.ui;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * How the console writes an instant on a screen: a UTC timestamp a person can read, the same shape
 * the attention, retention and scheduled-jobs screens already use.
 *
 * <p>It lives here because the framework's `UIUtils` formats dates and money but has no formatter
 * for an {@link Instant}, and every screen that shows a payment has to agree on the shape - a
 * receipt whose screen printed one timestamp one way and whose download printed it another would
 * read as two different records. A platform instant carries nanoseconds and a zone designator, which
 * is what a log line wants and not what an operator reading an invoice wants.
 */
final class Timestamps {

	private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'",
			Locale.ROOT);

	private Timestamps() {
	}

	/** The instant in UTC, or an em dash when there is none: an unpaid invoice has no payment date. */
	static String when(Instant instant) {
		return instant == null ? "—" : WHEN.format(instant.atOffset(ZoneOffset.UTC));
	}
}
