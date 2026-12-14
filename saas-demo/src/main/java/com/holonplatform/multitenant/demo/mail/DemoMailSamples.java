package com.holonplatform.multitenant.demo.mail;

import com.holonplatform.mail.MailAddress;
import com.holonplatform.mail.MailAttachment;
import com.holonplatform.mail.MailMessage;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The messages the demo drops into a mailbox.
 *
 * <h2>Why these four</h2>
 * <p>Three are recognisable and one deliberately is not. A demo that only ever shows the happy
 * path invites the obvious question — "what happens to everything else?" — and the honest answer
 * is the most reassuring part of the design: an unrecognised message is still recorded, still
 * surfaced to the owner, and never silently dropped.
 *
 * <p>The wording is ordinary business English rather than keyword soup, so the classifier is seen
 * doing something less trivial than matching an exact phrase. Each sample also carries the
 * structured detail the rules extract — a quantity, an invoice number, an amount — which is what
 * lets the handlers produce a specific reply instead of a form letter.
 */
public final class DemoMailSamples {

    private DemoMailSamples() {
    }

    /** The original brief: a customer asking to be quoted. */
    public static MailMessage.Builder quotationRequest() {
        return MailMessage.builder("sample")
                .from(MailAddress.of("priya@northwind.example", "Priya Raman"))
                .to(List.of(MailAddress.of("sales@example.test")))
                .subject("Request for quotation — steel brackets")
                .textBody("""
                        Hello,

                        We are planning a new assembly line and would like a price for
                        240 units of galvanised steel brackets.

                        Could you please quote your best price, including delivery to our
                        Pune facility? We would need them within six weeks.

                        Thanks,
                        Priya Raman
                        Northwind Manufacturing
                        """);
    }

    /** A supplier invoice, with the attachment the rules also look at. */
    public static MailMessage.Builder supplierInvoice() {
        return MailMessage.builder("sample")
                .from(MailAddress.of("accounts@blueridge.example", "Blue Ridge Supplies"))
                .to(List.of(MailAddress.of("sales@example.test")))
                .subject("Tax invoice INV-20418 for September deliveries")
                .textBody("""
                        Dear customer,

                        Please find attached our tax invoice for the deliveries made during
                        September.

                        Invoice number: INV-20418
                        Amount due: Rs. 184,500.00
                        Payment terms: 30 days

                        Regards,
                        Accounts, Blue Ridge Supplies
                        """)
                .attachment(MailAttachment.of("att-1", "invoice-INV-20418.pdf", "application/pdf",
                        "a pretend PDF".getBytes(StandardCharsets.UTF_8)));
    }

    /** A chase for money owed. */
    public static MailMessage.Builder paymentReminder() {
        return MailMessage.builder("sample")
                .from(MailAddress.of("credit@blueridge.example", "Blue Ridge Credit Control"))
                .to(List.of(MailAddress.of("sales@example.test")))
                .subject("Reminder: payment overdue on your account")
                .textBody("""
                        Dear customer,

                        Our records show an outstanding balance of Rs. 184,500.00 which is
                        now past its due date.

                        Kindly remit the amount at your earliest convenience, or let us know
                        if a payment date has already been scheduled.

                        Regards,
                        Credit Control
                        """);
    }

    /**
     * Something the rules will not recognise, on purpose.
     *
     * <p>It mentions neither a quotation, an invoice nor a payment, so it classifies as
     * {@code UNKNOWN}, matches no route, and falls through to the default handler.
     */
    public static MailMessage.Builder unrecognised() {
        return MailMessage.builder("sample")
                .from(MailAddress.of("events@tradefair.example", "India Trade Fair"))
                .to(List.of(MailAddress.of("sales@example.test")))
                .subject("You are invited to our annual industry mixer")
                .textBody("""
                        Hello,

                        Our annual industry mixer takes place next month and we would be
                        delighted to see you there. Registration is complimentary for
                        existing exhibitors.

                        Warm regards,
                        The events team
                        """);
    }
}
