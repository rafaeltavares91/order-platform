package dev.study.orderplatform.web.dto;

import java.util.UUID;

import dev.study.orderplatform.domain.model.Customer;

public record CustomerResponse(UUID id, String name, String currency) {

    public static CustomerResponse from(Customer customer) {
        return new CustomerResponse(customer.id(), customer.name(), customer.balance().currency().getCurrencyCode());
    }
}
