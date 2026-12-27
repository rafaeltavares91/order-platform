package dev.study.orderplatform.web.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

import dev.study.orderplatform.support.PostgreSqlIntegrationTest;

@SpringBootTest
@AutoConfigureMockMvc
class CustomerApiIntegrationTest extends PostgreSqlIntegrationTest {

    private static final String VALID = """
            {"document":"PrivateDoc","name":"Alex","currency":"CAD"}""";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void registersAtBothLimitsAndLinksOrderByPublicId() throws Exception {
        var document = " D".repeat(25);
        var name = "A".repeat(200);

        var result = register(VALID.replace("PrivateDoc", document).replace("Alex", name))
                .andExpect(status().isCreated()).andReturn();
        var body = mapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("id", "name", "currency");
        var id = UUID.fromString(body.get("id").stringValue());
        assertThat(id.version()).isEqualTo(7);
        assertThat(body.get("name").stringValue()).isEqualTo(name);
        assertThat(body.get("currency").stringValue()).isEqualTo("CAD");
        var row = jdbcTemplate.queryForMap("SELECT * FROM customers");
        assertThat(row).containsEntry("public_id", id).containsEntry("document", document)
                .containsEntry("name", name).containsEntry("balance_currency", "CAD")
                .containsEntry("balance", new BigDecimal("0.0000"))
                .containsEntry("updated_at", row.get("created_at"));
        assertThat(jdbcTemplate.queryForList("SELECT * FROM orders")).isEmpty();
        assertThat(jdbcTemplate.queryForList("SELECT * FROM outbox_messages")).isEmpty();

        var order = """
                {"creditDate":"2099-09-15","items":[{"customerId":"%s","amount":2,"currency":"CAD"}]}
                """.formatted(id);
        mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON).content(order)
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_orders:write"))))
                .andExpect(status().isCreated());
        assertThat(jdbcTemplate.queryForObject("SELECT customer_id FROM order_items", Long.class))
                .isEqualTo(row.get("id"));
    }

    static Stream<String> invalidRequests() {
        var invalid = Stream.<String>builder();
        for (var value : List.of("PrivateDoc", "Alex", "CAD")) {
            var quoted = "\"" + value + "\"";
            for (var replacement : List.of("null", "\"\"", "\"  \"", "123")) {
                invalid.add(VALID.replace(quoted, replacement));
            }
        }
        for (var field : List.of("id", "balance", "createdAt", "updatedAt", "unknown")) {
            invalid.add(VALID.replace("}", ",\"" + field + "\":1}"));
        }
        return invalid.add(VALID.replace("\"document\":\"PrivateDoc\",", ""))
                .add(VALID.replace("\"name\":\"Alex\",", ""))
                .add(VALID.replace(",\"currency\":\"CAD\"", ""))
                .add(VALID.replace("PrivateDoc", "x".repeat(51)))
                .add(VALID.replace("Alex", "x".repeat(201)))
                .add(VALID.replace("CAD", "cad"))
                .add(VALID.replace("CAD", "ZZZ"))
                .add(VALID.replace("CAD", "CA"))
                .add(VALID.replace("}", ""))
                .add(VALID + "{}").build();
    }

    @ParameterizedTest
    @MethodSource("invalidRequests")
    void rejectsInvalidInputWithoutDisclosingDocument(String request) throws Exception {
        var response = register(request).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Invalid request")).andReturn().getResponse();

        assertThat(response.getContentAsString()).doesNotContain("PrivateDoc");
        assertThat(jdbcTemplate.queryForList("SELECT * FROM customers")).isEmpty();
    }

    @Test
    void preservesFundedCustomerOnConflict() throws Exception {
        insertCustomer(UUID.randomUUID().toString(), "PrivateDoc", "Original");
        jdbcTemplate.update("UPDATE customers SET balance = 5, balance_currency = 'USD'");
        var original = jdbcTemplate.queryForMap("SELECT * FROM customers");

        var response = register(VALID).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Customer document already registered"))
                .andReturn().getResponse();

        assertThat(response.getContentAsString()).doesNotContain("PrivateDoc", "Original");
        assertThat(jdbcTemplate.queryForMap("SELECT * FROM customers")).isEqualTo(original);
    }

    @Test
    void persistsOnlyTheWinnerOfConcurrentRequests() throws Exception {
        var start = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = List.of("First", "Second").stream().map(name -> executor.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return register(VALID.replace("Alex", name)).andReturn().getResponse();
            })).toList();
            var responses = List.of(requests.get(0).get(), requests.get(1).get());
            assertThat(responses).extracting(response -> response.getStatus()).containsExactlyInAnyOrder(201, 409);
            var winner = responses.stream().filter(response -> response.getStatus() == 201).findFirst().orElseThrow();
            var body = mapper.readTree(winner.getContentAsByteArray());
            assertThat(jdbcTemplate.queryForMap("SELECT * FROM customers"))
                    .containsEntry("name", body.get("name").stringValue())
                    .containsEntry("document", "PrivateDoc")
                    .containsEntry("public_id", UUID.fromString(body.get("id").stringValue()));
        }
    }

    @Test
    void enforcesSeparateWriteScopesBeforeProcessing() throws Exception {
        mvc.perform(customerRequest(VALID)).andExpect(status().isUnauthorized());
        mvc.perform(customerRequest(VALID).header("Authorization", "Bearer invalid"))
                .andExpect(status().isUnauthorized());
        mvc.perform(customerRequest(VALID).with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_orders:write"))))
                .andExpect(status().isForbidden());
        mvc.perform(post("/orders").with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_customers:write"))))
                .andExpect(status().isForbidden());

        assertThat(jdbcTemplate.queryForList("SELECT * FROM customers")).isEmpty();
        assertThat(jdbcTemplate.queryForList("SELECT * FROM orders")).isEmpty();
    }

    private ResultActions register(String body) throws Exception {
        return mvc.perform(customerRequest(body)
                .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_customers:write"))));
    }

    private static MockHttpServletRequestBuilder customerRequest(String body) {
        return post("/customers").contentType(MediaType.APPLICATION_JSON).content(body);
    }
}
