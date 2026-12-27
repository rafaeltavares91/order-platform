package dev.study.orderplatform.domain.service;

import java.time.Clock;
import java.util.Currency;

import dev.study.orderplatform.domain.model.Customer;
import dev.study.orderplatform.domain.port.IdentifierGenerator;
import dev.study.orderplatform.domain.port.InsertCustomerPort;

public final class RegisterCustomerService {

    private final InsertCustomerPort customers;
    private final IdentifierGenerator identifiers;
    private final Clock clock;

    public RegisterCustomerService(InsertCustomerPort customers, IdentifierGenerator identifiers, Clock clock) {
        this.customers = customers;
        this.identifiers = identifiers;
        this.clock = clock;
    }

    public Customer register(String document, String name, Currency currency) {
        var customer = Customer.create(identifiers.nextId(), document, name, currency, clock.instant());
        customers.insert(customer);
        return customer;
    }
}
