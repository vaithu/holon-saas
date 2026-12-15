package com.holonplatform.multitenant.async;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import org.springframework.core.task.TaskDecorator;

/**
 * Spring {@link TaskDecorator} that captures the {@link TenantDetails} from the
 * submitting thread, binds it on the worker thread for the duration of the task, and
 * restores whatever the worker thread had bound beforehand when the task finishes.
 *
 * <p>Restoring rather than clearing is essential for a {@code CallerRunsPolicy} or a
 * synchronous executor: in those cases the task runs on the submitting thread itself, so
 * an unconditional {@code clear()} in a {@code finally} block would wipe the live
 * request's tenant context mid-flight. It is equally important for nested tasks executed
 * on a pooled worker thread that may already have a tenant bound.
 *
 * <p>Register this bean in any {@code Executor} or {@code ThreadPoolTaskExecutor} to
 * ensure that background tasks started from a request-scoped thread inherit the correct
 * tenant context.
 *
 * <h2>Why not InheritableThreadLocal?</h2>
 * <p>{@code InheritableThreadLocal} causes context to bleed between pooled threads when
 * a thread is reused for a different request. This decorator is the correct, safe
 * alternative: it captures the context at submission time and restores it precisely
 * for the duration of the task.
 *
 * <h2>Usage</h2>
 * <pre>{@code
 * @Bean
 * public ThreadPoolTaskExecutor applicationTaskExecutor(TenantAwareTaskDecorator decorator) {
 *     ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
 *     executor.setTaskDecorator(decorator);
 *     executor.setCorePoolSize(4);
 *     executor.initialize();
 *     return executor;
 * }
 * }</pre>
 *
 * <p>Also see {@link TenantContextRunnable} and {@link TenantContextCallable} for manual
 * wrapping without a full executor configuration.
 */
public class TenantAwareTaskDecorator implements TaskDecorator {

	@Override
	public Runnable decorate(Runnable runnable) {
		// Capture the context from the submitting thread
		TenantDetails capturedTenant = TenantContext.get().orElse(null);

		return () -> {
			TenantDetails previous = TenantContext.get().orElse(null);
			if (capturedTenant != null) {
				TenantContext.set(capturedTenant);
			} else {
				// A task submitted without a tenant must not inherit whatever the worker
				// happened to have bound for an unrelated task.
				TenantContext.clear();
			}
			try {
				runnable.run();
			} finally {
				if (previous != null) {
					TenantContext.set(previous);
				} else {
					TenantContext.clear();
				}
			}
		};
	}
}

