package com.holonplatform.multitenant.admin.console;

import java.time.Duration;

import com.holonplatform.multitenant.lifecycle.DataDisposition;
import com.holonplatform.multitenant.lifecycle.ExportFormat;

/**
 * The platform defaults a termination falls back to, shown in the terminate wizard so an operator
 * sees what a request that leaves a field unset would mean.
 *
 * @param retention       default retention window before the data disposition is applied
 * @param disposition     default disposition (delete or anonymise)
 * @param exportFormat    default export format
 * @param exportRequired  whether termination refuses to complete without a real export
 * @param exportDirectory the server directory the export is written to
 */
public record LifecycleDefaults(Duration retention, DataDisposition disposition, ExportFormat exportFormat,
		boolean exportRequired, String exportDirectory) {
}
