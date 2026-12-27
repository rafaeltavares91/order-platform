package dev.study.orderplatform.web.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

public record RegisterCustomerRequest(
        @NotBlank @Size(max = 50) String document,
        @NotBlank @Size(max = 200) String name,
        @NotBlank @Pattern(regexp = "[A-Z]{3}") String currency) {

    @JsonCreator
    public static RegisterCustomerRequest from(
            @JsonProperty("document") JsonNode document,
            @JsonProperty("name") JsonNode name,
            @JsonProperty("currency") JsonNode currency) {
        return new RegisterCustomerRequest(text(document), text(name), text(currency));
    }

    private static String text(JsonNode value) {
        return value != null && value.isString() ? value.stringValue() : null;
    }
}
