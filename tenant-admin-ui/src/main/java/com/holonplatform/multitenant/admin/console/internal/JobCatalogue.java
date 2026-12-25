package com.holonplatform.multitenant.admin.console.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.holonplatform.multitenant.admin.console.JobRunSummary;
import com.holonplatform.multitenant.job.JobRunState;

/**
 * The scheduled jobs the console can name, and the rows it builds from what the platform recorded.
 *
 * <h2>Why the console names the jobs</h2>
 * <p>The platform records a job under its lock name and nothing else: a lock name is what a
 * multi-instance deployment coordinates on, and it is the only identifier every module agrees on.
 * The name an operator reads, and the sentence saying what the job does, are therefore the console's
 * own - written here rather than guessed from a lock name.
 *
 * <h2>Why a job with no run is still listed</h2>
 * <p>"No run was recorded" is an answer: it tells an operator that a job is switched off, or has
 * never won its lock, without them having to know which jobs exist. A job the console does not know
 * is listed too, under its lock name - a job that ran must never be missing from the screen.
 */
final class JobCatalogue {

	/** One job the console can name. */
	private record Known(String jobName, String job, String what) {
	}

	private static final List<Known> KNOWN = List.of(
			new Known("tenant.provisioning.reaper", "Stale provisioning reaper",
					"Resumes tenants stranded in PROVISIONING and abandons the ones that stay stuck."),
			new Known("tenant.lifecycle.offboarding", "Offboarding reaper",
					"Advances terminations: export, purge and tombstone."),
			new Known("quota.reconciliation", "Quota reconciliation",
					"Resets the shared quota counters to the usage the providers report."),
			new Known("audit.retention", "Audit retention",
					"Purges audit entries older than the configured retention period."),
			new Known("billing.renewals", "Subscription renewals",
					"Renews or expires subscriptions whose period has ended."),
			new Known("billing.dunning", "Dunning",
					"Retries due payments and suspends tenants whose grace period has expired."),
			new Known("billing.usage.reconciliation", "Usage reconciliation",
					"Issues catch-up usage invoices and repairs usage records left pointing at a deleted invoice."));

	private JobCatalogue() {
	}

	/**
	 * Every job the console lists, in a declared order, each with the run recorded for it.
	 *
	 * @param recorded  what the platform recorded, one entry per job that has a run
	 * @param persistent whether this deployment records job runs at all
	 */
	static List<JobRunSummary> rows(List<JobRunState> recorded, boolean persistent) {
		Map<String, JobRunState> byName = new LinkedHashMap<>();
		for (JobRunState state : recorded) {
			byName.put(state.jobName(), state);
		}
		List<JobRunSummary> rows = new ArrayList<>();
		for (Known known : KNOWN) {
			rows.add(row(known.jobName(), known.job(), known.what(), byName.remove(known.jobName()), persistent));
		}
		// A job the console does not know is still a job that ran: an unknown name must not vanish
		// from the screen, or an operator would read a shorter list than the platform recorded.
		byName.keySet().stream().sorted()
				.forEach(name -> rows.add(row(name, name, "Recorded by the platform; the console has no description "
						+ "for this job.", byName.get(name), persistent)));
		return List.copyOf(rows);
	}

	private static JobRunSummary row(String jobName, String job, String what, JobRunState recorded,
			boolean persistent) {
		return recorded == null ? JobRunSummary.neverRan(jobName, job, what, persistent)
				: JobRunSummary.of(jobName, job, what, recorded);
	}
}
