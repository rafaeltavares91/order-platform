package dev.study.orderplatform.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import dev.study.orderplatform.domain.model.Money;
import dev.study.orderplatform.domain.port.InsertCustomerPort;

class RegisterCustomerServiceTest {

    private static final UUID ID = UUID.fromString("01994d56-1200-7000-8000-000000000004");
    private static final Instant NOW = Instant.parse("2026-09-14T12:00:00Z");
    private static final Currency CAD = Currency.getInstance("CAD");

    private final InsertCustomerPort customers = mock(InsertCustomerPort.class);
    private final RegisterCustomerService service =
            new RegisterCustomerService(customers, () -> ID, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void insertsAndReturnsCustomerWithServerDefaults() {
        var customer = service.register(" Doc ", "Alex", CAD);

        verify(customers).insert(customer);
        assertThat(customer.id()).isEqualTo(ID);
        assertThat(customer.document()).isEqualTo(" Doc ");
        assertThat(customer.name()).isEqualTo("Alex");
        assertThat(customer.balance()).isEqualTo(Money.zero(CAD));
        assertThat(customer.createdAt()).isEqualTo(NOW);
        assertThat(customer.updatedAt()).isEqualTo(NOW);
    }

    @Test
    void rejectsBlankDocumentBeforeInsertion() {
        assertThatThrownBy(() -> service.register(" ", "Alex", CAD))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(customers);
    }
}
