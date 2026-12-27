package dev.study.orderplatform.domain.port;

import dev.study.orderplatform.domain.model.Customer;

public interface InsertCustomerPort {

    void insert(Customer customer);
}
