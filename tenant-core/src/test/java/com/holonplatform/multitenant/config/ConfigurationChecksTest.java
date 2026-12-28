package com.holonplatform.multitenant.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The checks every {@code @ConfigurationProperties} class in the framework validates with: what
 * passes, what fails, and — because an operator reads the message and nothing else — that a failure
 * names the property and shows the bound value.
 */
class ConfigurationChecksTest {

	@Test
	void notNull_acceptsAValue_andNamesThePropertyWhenItIsMissing() {
		assertThatCode(() -> ConfigurationChecks.requireNotNull("x", "holon.tenant.p")).doesNotThrowAnyException();

		assertThatThrownBy(() -> ConfigurationChecks.requireNotNull(null, "holon.tenant.p"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.p")
				.hasMessageContaining("must not be null");
	}

	@Test
	void notBlank_rejectsNullEmptyAndWhitespaceOnly() {
		assertThatCode(() -> ConfigurationChecks.requireNotBlank("X-Tenant-ID", "holon.tenant.header-name"))
				.doesNotThrowAnyException();

		for (String invalid : new String[] { null, "", "   " }) {
			assertThatThrownBy(() -> ConfigurationChecks.requireNotBlank(invalid, "holon.tenant.header-name"))
					.isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("holon.tenant.header-name")
					.hasMessageContaining("must not be blank");
		}
	}

	@Test
	void positive_rejectsZeroAndNegative() {
		assertThatCode(() -> ConfigurationChecks.requirePositive(1L, "holon.tenant.p")).doesNotThrowAnyException();

		assertThatThrownBy(() -> ConfigurationChecks.requirePositive(0L, "holon.tenant.p"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("must be greater than 0")
				.hasMessageContaining("configured value: 0");
		assertThatThrownBy(() -> ConfigurationChecks.requirePositive(-5L, "holon.tenant.p"))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void notNegative_acceptsZero() {
		assertThatCode(() -> ConfigurationChecks.requireNotNegative(0L, "holon.tenant.p")).doesNotThrowAnyException();
		assertThatThrownBy(() -> ConfigurationChecks.requireNotNegative(-1L, "holon.tenant.p"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("must not be negative");
	}

	@Test
	void inRange_isInclusiveOnBothEnds() {
		assertThatCode(() -> ConfigurationChecks.requireInRange(1L, 1L, 10L, "holon.tenant.p"))
				.doesNotThrowAnyException();
		assertThatCode(() -> ConfigurationChecks.requireInRange(10L, 1L, 10L, "holon.tenant.p"))
				.doesNotThrowAnyException();

		assertThatThrownBy(() -> ConfigurationChecks.requireInRange(11L, 1L, 10L, "holon.tenant.p"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("must be between 1 and 10")
				.hasMessageContaining("configured value: 11");
	}

	@Test
	void durations_rejectNullZeroAndNegative() {
		assertThatCode(() -> ConfigurationChecks.requirePositive(Duration.ofMillis(1), "holon.tenant.p"))
				.doesNotThrowAnyException();

		for (Duration invalid : new Duration[] { null, Duration.ZERO, Duration.ofSeconds(-1) }) {
			assertThatThrownBy(() -> ConfigurationChecks.requirePositive(invalid, "holon.tenant.p"))
					.isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("strictly positive duration");
		}

		assertThatCode(() -> ConfigurationChecks.requireNotNegative(Duration.ZERO, "holon.tenant.p"))
				.doesNotThrowAnyException();
		assertThatThrownBy(() -> ConfigurationChecks.requireNotNegative(null, "holon.tenant.p"))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void noBlankEntries_rejectsNullListAndBlankEntries() {
		assertThatCode(() -> ConfigurationChecks.requireNoBlankEntries(List.of("/actuator/**"), "holon.tenant.p"))
				.doesNotThrowAnyException();
		assertThatCode(() -> ConfigurationChecks.requireNoBlankEntries(new ArrayList<>(), "holon.tenant.p"))
				.doesNotThrowAnyException();

		assertThatThrownBy(() -> ConfigurationChecks.requireNoBlankEntries(null, "holon.tenant.p"))
				.isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> ConfigurationChecks.requireNoBlankEntries(Arrays.asList("/ok", "  "), "holon.tenant.p"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("must not contain a null or blank entry");
		assertThatThrownBy(() -> ConfigurationChecks.requireNoBlankEntries(Arrays.asList("/ok", null), "holon.tenant.p"))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void noBlankKeys_rejectsNullMapAndBlankKeys() {
		Map<String, Integer> valid = new LinkedHashMap<>();
		valid.put("STARTER", Integer.valueOf(1000));
		assertThatCode(() -> ConfigurationChecks.requireNoBlankKeys(valid, "holon.tenant.p"))
				.doesNotThrowAnyException();

		assertThatThrownBy(() -> ConfigurationChecks.requireNoBlankKeys(null, "holon.tenant.p"))
				.isInstanceOf(IllegalStateException.class);

		Map<String, Integer> blankKey = new LinkedHashMap<>();
		blankKey.put(" ", Integer.valueOf(1));
		assertThatThrownBy(() -> ConfigurationChecks.requireNoBlankKeys(blankKey, "holon.tenant.p"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("must not contain a null or blank key");
	}

	@Test
	void require_reportsTheRequirementAndTheBoundValue() {
		assertThatCode(() -> ConfigurationChecks.require(true, "holon.tenant.p", "must hold", "x"))
				.doesNotThrowAnyException();

		assertThatThrownBy(() -> ConfigurationChecks.require(false, "holon.tenant.p", "must be at least 1", "0"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.p")
				.hasMessageContaining("must be at least 1")
				.hasMessageContaining("configured value: 0");
	}

	@Test
	void everyMessageStartsTheSameWay_soAnOperatorCanGrepForIt() {
		assertThatThrownBy(() -> ConfigurationChecks.requirePositive(0L, "holon.tenant.p"))
				.hasMessageStartingWith("Invalid configuration: holon.tenant.p ");
	}
}