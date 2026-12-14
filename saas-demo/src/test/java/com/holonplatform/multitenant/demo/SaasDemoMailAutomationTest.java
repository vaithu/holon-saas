package com.holonplatform.multitenant.demo;

import static org.assertj.core.api.Assertions.assertThat;

import com.holonplatform.mail.classify.MailCategory;
import com.holonplatform.mail.classify.StandardCategories;
import com.holonplatform.mail.processor.MailProcessingReport;
import com.holonplatform.mail.processor.ProcessingStatus;
import com.holonplatform.mail.store.ProcessedMessageRecord;
import com.holonplatform.mail.store.ProcessedMessageStore;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.demo.mail.DemoMailAutomation;
import com.holonplatform.multitenant.demo.mail.DemoMailSamples;
import com.holonplatform.multitenant.demo.mail.DemoMailbox;
import com.holonplatform.multitenant.demo.mail.DemoMailboxRegistry;
import com.holonplatform.multitenant.demo.service.DemoLedger;
import com.holonplatform.multitenant.demo.service.DemoTenantProvisioner;
import com.holonplatform.multitenant.demo.support.TestWorkspaceIds;
import com.holonplatform.multitenant.mail.TenantMailService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

/**
 * F28 — proves the mail automation does what the Mailbox view claims it does.
 *
 * <p>Driven through {@link TenantMailService} rather than the processor, because the service is
 * what the button calls and what the scheduler calls. Everything interesting about the
 * multi-tenant behaviour — context binding, the per-tenant account, the lease — lives there, and
 * a test that reached past it would prove none of it.
 */
@SpringBootTest
class SaasDemoMailAutomationTest {

    @Autowired private DemoTenantProvisioner provisioner;
    @Autowired private DemoMailboxRegistry mailboxes;
    @Autowired private TenantMailService mailService;
    @Autowired private ProcessedMessageStore activityStore;
    @Autowired private DemoLedger ledger;

    @Test
    void recognisesEachKindOfMessageAndActsOnItAccordingly() {

        TenantDetails tenant = signUp("mailco");
        DemoMailbox mailbox = mailboxes.mailboxOf(tenant.tenantId());

        mailbox.deliver(DemoMailSamples.quotationRequest());
        mailbox.deliver(DemoMailSamples.supplierInvoice());
        mailbox.deliver(DemoMailSamples.paymentReminder());
        mailbox.deliver(DemoMailSamples.unrecognised());

        MailProcessingReport report = mailService.poll(tenant).orElseThrow();

        assertThat(report.fetched()).isEqualTo(4);
        assertThat(report.failed()).isZero();

        List<ProcessedMessageRecord> activity = activityFor(tenant);
        assertThat(activity).hasSize(4);

        // Each message was recognised as the thing it is.
        assertThat(categoryOf(activity, "quotation"))
                .isEqualTo(StandardCategories.QUOTATION_REQUEST.id());
        assertThat(categoryOf(activity, "invoice")).isEqualTo(StandardCategories.INVOICE.id());
        assertThat(categoryOf(activity, "payment")).isEqualTo(StandardCategories.PAYMENT_REQUEST.id());

        // The quotation was priced, answered and given a reference; the invoice was booked
        // without a reply. That asymmetry is the whole point of routing per category.
        ProcessedMessageRecord quotation = recordMatching(activity, "quotation");
        assertThat(quotation.status()).isEqualTo(ProcessingStatus.HANDLED);
        assertThat(quotation.findReference()).hasValueSatisfying(ref -> assertThat(ref).startsWith("Q-"));

        assertThat(mailbox.sentReplies()).hasSize(2);
        assertThat(mailbox.sentReplies().get(0).body()).contains("Quotation Q-");

        assertThat(ledger.entries(tenant.tenantId()))
                .anySatisfy(entry -> assertThat(entry).contains("Quotation Q-"))
                .anySatisfy(entry -> assertThat(entry).contains("Supplier invoice INV-20418"));
    }

    @Test
    void labelsTheMailboxSoTheOwnerSeesTheOutcomeWithoutOpeningTheApp() {

        TenantDetails tenant = signUp("labelco");
        DemoMailbox mailbox = mailboxes.mailboxOf(tenant.tenantId());
        mailbox.deliver(DemoMailSamples.quotationRequest());

        mailService.poll(tenant);

        assertThat(mailbox.messages()).singleElement().satisfies(message -> {
            assertThat(message.labelNames())
                    .contains("Auto/" + StandardCategories.QUOTATION_REQUEST.id(),
                            DemoMailAutomation.LABEL_QUOTED,
                            DemoMailAutomation.LABEL_PROCESSED);
            assertThat(message.unread()).isFalse();
        });
    }

    /**
     * The guarantee that makes an unattended poller safe to run every minute.
     *
     * <p>Without it, every cycle would re-quote every request still sitting in the inbox.
     *
     * <p>Note <em>how</em> the second pass does nothing: it fetches nothing at all. The processed
     * label applied by the first pass excludes the message from the fetch query, so the saving is
     * made before any message is transferred, not after. The activity store is the second line of
     * defence behind that — it catches the case where a message is fetched again anyway, because
     * someone removed the label by hand or the mailbox was re-scanned from a date.
     */
    @Test
    void processesEachMessageExactlyOnceEvenWhenPolledRepeatedly() {

        TenantDetails tenant = signUp("idemco");
        mailboxes.mailboxOf(tenant.tenantId()).deliver(DemoMailSamples.quotationRequest());

        MailProcessingReport first = mailService.poll(tenant).orElseThrow();
        MailProcessingReport second = mailService.poll(tenant).orElseThrow();

        assertThat(first.handled()).isEqualTo(1);
        assertThat(second.fetched()).isZero();
        assertThat(second.handled()).isZero();

        assertThat(mailboxes.mailboxOf(tenant.tenantId()).sentReplies()).hasSize(1);
        assertThat(activityFor(tenant)).hasSize(1);
    }

    /** Nothing is dropped: an unrecognised message is still recorded for the owner to see. */
    @Test
    void recordsMessagesNobodyRecognised() {

        TenantDetails tenant = signUp("unknownco");
        mailboxes.mailboxOf(tenant.tenantId()).deliver(DemoMailSamples.unrecognised());

        mailService.poll(tenant);

        assertThat(activityFor(tenant)).singleElement().satisfies(record -> {
            assertThat(record.category().id()).isEqualTo(MailCategory.UNKNOWN.id());
            assertThat(record.isTerminal()).isTrue();
        });
    }

    /**
     * Two workspaces, two mailboxes, two schemas.
     *
     * <p>The activity rows are read back inside each tenant's own context, so this asserts real
     * schema isolation rather than a {@code where tenant_id = ?} filter.
     */
    @Test
    void keepsOneWorkspacesMailCompletelySeparateFromAnothers() {

        TenantDetails first = signUp("alpha");
        TenantDetails second = signUp("beta");

        mailboxes.mailboxOf(first.tenantId()).deliver(DemoMailSamples.quotationRequest());
        mailboxes.mailboxOf(second.tenantId()).deliver(DemoMailSamples.supplierInvoice());

        mailService.poll(first);
        mailService.poll(second);

        assertThat(activityFor(first)).singleElement().satisfies(record -> assertThat(
                record.category().id()).isEqualTo(StandardCategories.QUOTATION_REQUEST.id()));
        assertThat(activityFor(second)).singleElement().satisfies(record -> assertThat(
                record.category().id()).isEqualTo(StandardCategories.INVOICE.id()));

        assertThat(mailboxes.mailboxOf(second.tenantId()).sentReplies()).isEmpty();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private TenantDetails signUp(String prefix) {
        String workspace = TestWorkspaceIds.uniqueWorkspaceId(prefix);
        return provisioner.signUpWorkspace(workspace, prefix + " Ltd",
                "owner@" + workspace + ".test", "owner-secret");
    }

    private List<ProcessedMessageRecord> activityFor(TenantDetails tenant) {
        return TenantContextTemplate.call(tenant, () -> activityStore.findRecent(
                ProcessedMessageStore.ActivityQuery.ofAccount(
                        DemoMailboxRegistry.addressFor(tenant.tenantId()), 50)));
    }

    private static ProcessedMessageRecord recordMatching(List<ProcessedMessageRecord> activity,
            String subjectFragment) {
        return activity.stream()
                .filter(record -> record.subject().toLowerCase().contains(subjectFragment))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "No activity record with a subject containing '" + subjectFragment + "'"));
    }

    private static String categoryOf(List<ProcessedMessageRecord> activity, String subjectFragment) {
        return recordMatching(activity, subjectFragment).category().id();
    }
}
