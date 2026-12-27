package dev.study.orderplatform.persistence.adapter;

import java.util.Set;
import java.util.UUID;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import dev.study.orderplatform.domain.exception.DuplicateCustomerDocumentException;
import dev.study.orderplatform.domain.model.Customer;
import dev.study.orderplatform.domain.port.CustomerExistencePort;
import dev.study.orderplatform.domain.port.InsertCustomerPort;
import dev.study.orderplatform.persistence.entity.CustomerEntity;
import dev.study.orderplatform.persistence.repository.CustomerRepository;

@Repository
public class CustomerPersistenceAdapter implements CustomerExistencePort, InsertCustomerPort {

    private final CustomerRepository repository;

    public CustomerPersistenceAdapter(CustomerRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional
    public void insert(Customer customer) {
        try {
            repository.saveAndFlush(CustomerEntity.from(customer));
        } catch (DataIntegrityViolationException failure) {
            if (failure.getCause() instanceof ConstraintViolationException violation
                    && "uq_customers_document".equals(violation.getConstraintName())) {
                throw new DuplicateCustomerDocumentException(failure);
            }
            throw failure;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Set<UUID> findExistingIds(Set<UUID> customerIds) {
        if (customerIds.isEmpty()) {
            return Set.of();
        }
        return repository.findExistingIds(customerIds);
    }
}
