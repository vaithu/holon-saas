package com.holonplatform.multitenant.billing.invoicing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

/**
 * Unit tests for {@link InvoiceNumberFormatter}.
 *
 * <p>The format is part of the invoice's external identity (it ends up on PDFs and in tax
 * filings), so the exact zero-padded, locale-independent shape is pinned here.
 */
class InvoiceNumberFormatterTest {

    @Test
    @DisplayName("formats with the prefix and zero padding")
    void format_padsWithPrefix() {
        InvoiceNumberFormatter formatter = new InvoiceNumberFormatter("INV-", 6);

        assertThat(formatter.format(1L)).isEqualTo("INV-000001");
        assertThat(formatter.format(42L)).isEqualTo("INV-000042");
        assertThat(formatter.format(0L)).isEqualTo("INV-000000");
    }

    @Test
    @DisplayName("a number wider than the padding is not truncated")
    void format_doesNotTruncateWiderNumbers() {
        InvoiceNumberFormatter formatter = new InvoiceNumberFormatter("INV-", 4);

        assertThat(formatter.format(1234567L)).isEqualTo("INV-1234567");
    }

    @Test
    @DisplayName("an empty prefix is allowed and yields the bare padded number")
    void format_allowsEmptyPrefix() {
        InvoiceNumberFormatter formatter = new InvoiceNumberFormatter("", 3);

        assertThat(formatter.format(7L)).isEqualTo("007");
    }

    @Test
    @DisplayName("rejects a negative sequence value")
    void format_rejectsNegativeNumber() {
        InvoiceNumberFormatter formatter = new InvoiceNumberFormatter("INV-", 6);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> formatter.format(-1L))
                .withMessageContaining("negative");
    }

    @Test
    @DisplayName("rejects a padding outside 1..18 and a null prefix at construction")
    void constructor_validatesInputs() {
        assertThatIllegalArgumentException().isThrownBy(() -> new InvoiceNumberFormatter("INV-", 0));
        assertThatIllegalArgumentException().isThrownBy(() -> new InvoiceNumberFormatter("INV-", 19));
        assertThatNullPointerException().isThrownBy(() -> new InvoiceNumberFormatter(null, 6));
    }

    @Test
    @DisplayName("exposes its configuration")
    void getters_exposeConfiguration() {
        InvoiceNumberFormatter formatter = new InvoiceNumberFormatter("ACME-", 8);

        assertThat(formatter.getPrefix()).isEqualTo("ACME-");
        assertThat(formatter.getPadding()).isEqualTo(8);
    }
}
