package dev.study.orderplatform.domain.exception;

public final class DuplicateCustomerDocumentException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public DuplicateCustomerDocumentException(Throwable cause) {
        super("Customer document already registered", cause);
    }
}
