package dev.study.orderplatform.web.controller;

import java.util.Currency;

import jakarta.validation.Valid;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import dev.study.orderplatform.domain.exception.DuplicateCustomerDocumentException;
import dev.study.orderplatform.domain.service.RegisterCustomerService;
import dev.study.orderplatform.web.dto.CustomerResponse;
import dev.study.orderplatform.web.dto.RegisterCustomerRequest;

@RestController
public class CustomerController {

    private final RegisterCustomerService service;

    public CustomerController(RegisterCustomerService service) {
        this.service = service;
    }

    @PostMapping(path = "/customers", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public CustomerResponse register(@Valid @RequestBody RegisterCustomerRequest request) {
        var currency = Currency.getInstance(request.currency());
        return CustomerResponse.from(service.register(request.document(), request.name(), currency));
    }

    @ExceptionHandler(DuplicateCustomerDocumentException.class)
    public ProblemDetail conflict(DuplicateCustomerDocumentException exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class})
    public ProblemDetail invalidRequest() {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Request validation failed");
        problem.setTitle("Invalid request");
        return problem;
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ProblemDetail databaseFailure() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Customer registration failed");
    }
}
