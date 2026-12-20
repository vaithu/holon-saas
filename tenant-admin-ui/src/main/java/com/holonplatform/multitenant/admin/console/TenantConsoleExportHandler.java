package com.holonplatform.multitenant.admin.console;

import java.nio.file.Path;
import java.util.Optional;

import com.holonplatform.multitenant.lifecycle.ExportFormat;
import com.vaadin.flow.server.streams.DownloadHandler;

/**
 * How an operator gets the export that termination wrote.
 *
 * <p>Offboarding writes the export to a directory on the server
 * ({@code holon.tenant.lifecycle.export-directory}); the platform has no opinion about how an
 * operator obtains it. An application that stores exports somewhere reachable (object storage, a
 * download endpoint) registers this handler and the console offers a download; without one the
 * console shows the server path and says that it has to be collected there.
 */
public interface TenantConsoleExportHandler {

	/**
	 * Returns a resource the browser can download for the export written at {@code exportPath}.
	 *
	 * @param tenantId   the terminated tenant
	 * @param format     the format the export was written in
	 * @param exportPath the directory (or file) the platform wrote, as recorded on the lifecycle snapshot
	 * @return the downloadable resource, or empty when this handler cannot serve it
	 */
	Optional<DownloadHandler> resource(String tenantId, ExportFormat format, Path exportPath);
}
