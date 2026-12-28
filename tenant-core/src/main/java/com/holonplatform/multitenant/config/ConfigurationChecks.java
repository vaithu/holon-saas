package com.holonplatform.multitenant.config;

import java.time.Duration;
import java.util.Collection;
import java.util.Map;

/**
 * Dependency-free validation for {@code @ConfigurationProperties} classes.
 *
 * <h2>Why not Bean Validation</h2>
 * <p>The framework's property classes are bound in applications that have no reason to put
 * {@code spring-boot-starter-validation} on their classpath just because a framework module has a
 * {@link Duration} that must be positive. These checks therefore use nothing but the JDK, and every
 * failure names the property, what it must satisfy, and the value that was actually bound — a
 * startup failure an operator can act on without reading the framework's source.
 *
 * <h2>How a properties class uses it</h2>
 * <p>The class implements
 * {@link org.springframework.beans.factory.InitializingBean} and validates from
 * {@code afterPropertiesSet()}, which Spring calls after binding. A failure aborts the context
 * refresh with this message as the root cause:
 *
 * <pre>{@code
 * @ConfigurationProperties(prefix = "holon.tenant.console")
 * public class TenantConsoleProperties implements InitializingBean {
 *
 *     public void validate() {
 *         ConfigurationChecks.requirePositive(pageSize, "holon.tenant.console.page-size");
 *     }
 *
 *     @Override
 *     public void afterPropertiesSet() {
 *         validate();
 *     }
 * }
 * }</pre>
 *
 * <p>Every check throws {@link IllegalStateException}: a property that cannot work is a startup
 * failure, never a warning. {@code validate()} is public so a test can assert the rule without
 * starting a context.
 */
public final class ConfigurationChecks {

	private ConfigurationChecks() {
	}

	/** Requires a value to be present. */
	public static void requireNotNull(Object value, String property) {
		if (value == null) {
			throw invalid(property, "must not be null", null);
		}
	}

	/** Requires a string to be present and to hold something other than whitespace. */
	public static void requireNotBlank(String value, String property) {
		if (value == null || value.isBlank()) {
			throw invalid(property, "must not be blank", value);
		}
	}

	/** Requires a number to be strictly greater than zero. */
	public static void requirePositive(long value, String property) {
		if (value <= 0L) {
			throw invalid(property, "must be greater than 0", Long.valueOf(value));
		}
	}

	/** Requires a number to be zero or greater. */
	public static void requireNotNegative(long value, String property) {
		if (value < 0L) {
			throw invalid(property, "must not be negative", Long.valueOf(value));
		}
	}

	/** Requires a number to fall inside an inclusive range. */
	public static void requireInRange(long value, long min, long max, String property) {
		if (value < min || value > max) {
			throw invalid(property, "must be between " + min + " and " + max + " (inclusive)",
					Long.valueOf(value));
		}
	}

	/** Requires a duration to be present and strictly longer than zero. */
	public static void requirePositive(Duration value, String property) {
		if (value == null || value.isZero() || value.isNegative()) {
			throw invalid(property, "must be a strictly positive duration", value);
		}
	}

	/** Requires a duration to be present and not negative. */
	public static void requireNotNegative(Duration value, String property) {
		if (value == null || value.isNegative()) {
			throw invalid(property, "must not be a negative duration", value);
		}
	}

	/**
	 * Requires a list of strings to be present and to hold no {@code null} or blank entry: a blank
	 * pattern or path silently matches nothing, which reads as "the feature is not working" rather
	 * than "the configuration is wrong".
	 */
	public static void requireNoBlankEntries(Collection<String> values, String property) {
		if (values == null) {
			throw invalid(property, "must not be null", null);
		}
		for (String value : values) {
			if (value == null || value.isBlank()) {
				throw invalid(property, "must not contain a null or blank entry", values);
			}
		}
	}

	/** Requires a map to be present and to hold no {@code null} or blank key. */
	public static void requireNoBlankKeys(Map<String, ?> values, String property) {
		if (values == null) {
			throw invalid(property, "must not be null", null);
		}
		for (String key : values.keySet()) {
			if (key == null || key.isBlank()) {
				throw invalid(property, "must not contain a null or blank key", values);
			}
		}
	}

	/**
	 * Requires an arbitrary condition to hold.
	 *
	 * @param condition   what must be true
	 * @param property    the property the rule is about, in {@code prefix.name} form
	 * @param requirement what the property must satisfy, as a sentence fragment ("must be at least
	 *                     as long as ...")
	 * @param actualValue the value that was bound, shown in the failure message
	 */
	public static void require(boolean condition, String property, String requirement, Object actualValue) {
		if (!condition) {
			throw invalid(property, requirement, actualValue);
		}
	}

	private static IllegalStateException invalid(String property, String requirement, Object actualValue) {
		return new IllegalStateException("Invalid configuration: " + property + " " + requirement
				+ " (configured value: " + actualValue + ")");
	}
}