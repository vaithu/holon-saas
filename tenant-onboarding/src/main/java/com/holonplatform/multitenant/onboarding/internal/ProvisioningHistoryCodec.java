package com.holonplatform.multitenant.onboarding.internal;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes;
import com.holonplatform.multitenant.onboarding.ProvisioningHistoryEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON codec for the capped provisioning history array stored on a tenant record.
 *
 * <p>Kept internal to the onboarding module; callers read history through
 * {@code TenantOnboardingService#provisioningHistory(String)}. Entries are encoded as plain
 * maps rather than using Jackson's record support so the serialized shape is stable across
 * Jackson upgrades.
 */
public final class ProvisioningHistoryCodec {

	private static final Logger log = LoggerFactory.getLogger(ProvisioningHistoryCodec.class);

	/** Upper bound on retained entries, so a tenant retried forever cannot bloat the attribute. */
	public static final int MAX_ENTRIES = 50;

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final TypeReference<List<Map<String, Object>>> LIST_OF_MAPS = new TypeReference<>() {
	};

	private ProvisioningHistoryCodec() {
	}

	/**
	 * Decodes the stored JSON array. Missing/blank input returns an empty list; corrupt JSON is
	 * logged and treated as empty (history is observability data and must not break onboarding).
	 */
	public static List<ProvisioningHistoryEntry> decode(String json) {
		if (json == null || json.isBlank()) {
			return List.of();
		}
		try {
			List<Map<String, Object>> raw = MAPPER.readValue(json, LIST_OF_MAPS);
			if (raw == null || raw.isEmpty()) {
				return List.of();
			}
			List<ProvisioningHistoryEntry> entries = new ArrayList<>(raw.size());
			for (Map<String, Object> map : raw) {
				if (map == null) {
					continue;
				}
				Object occurred = map.get("occurredAt");
				Object event = map.get("event");
				if (occurred == null || event == null) {
					continue;
				}
				Object detail = map.get("detail");
				entries.add(new ProvisioningHistoryEntry(
						Instant.parse(String.valueOf(occurred)),
						String.valueOf(event),
						detail == null ? null : String.valueOf(detail)));
			}
			return List.copyOf(entries);
		} catch (Exception e) {
			log.warn("Could not decode provisioning history JSON ({}); treating history as empty",
					e.getMessage());
			return List.of();
		}
	}

	/** Encodes entries as a JSON array. */
	public static String encode(List<ProvisioningHistoryEntry> entries) {
		List<Map<String, Object>> raw = new ArrayList<>(entries.size());
		for (ProvisioningHistoryEntry entry : entries) {
			Map<String, Object> map = new LinkedHashMap<>();
			map.put("occurredAt", entry.occurredAt().toString());
			map.put("event", entry.event());
			map.put("detail", entry.detail());
			raw.add(map);
		}
		try {
			return MAPPER.writeValueAsString(raw);
		} catch (Exception e) {
			throw new IllegalStateException("Could not serialize provisioning history", e);
		}
	}

	/** Appends an entry to the encoded history, keeping at most {@link #MAX_ENTRIES} entries. */
	public static String append(String existingJson, ProvisioningHistoryEntry entry) {
		List<ProvisioningHistoryEntry> entries = new ArrayList<>(decode(existingJson));
		entries.add(entry);
		while (entries.size() > MAX_ENTRIES) {
			entries.remove(0);
		}
		return encode(entries);
	}

	/**
	 * Returns a copy of {@code tenant} with {@code entry} appended to its provisioning history.
	 */
	public static TenantDetails append(TenantDetails tenant, ProvisioningHistoryEntry entry) {
		String existing = tenant.attributes().get(TenantLifecycleAttributes.PROVISIONING_HISTORY);
		return tenant.toBuilder()
				.attribute(TenantLifecycleAttributes.PROVISIONING_HISTORY, append(existing, entry))
				.build();
	}
}
