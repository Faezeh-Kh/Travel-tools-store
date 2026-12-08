package com.store.traveltools.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;

import com.store.traveltools.common.dto.ErrorResponse;

// Which database constraint violations are a conflict the client caused (409) and which are a bug (500). The
// exceptions are built like the ones Spring's JPA translation produces: the SQLException sits further down the
// cause chain. That a real duplicate from PostgreSQL ends up here as a 409 is shown by the concurrency tests
// (e.g. AdminVariantConcurrencyTest).
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    private static DataIntegrityViolationException violation(String sqlState) {
        SQLException sqlException = new SQLException(
                "ERROR: violates constraint \"uq_product_variants_sku\" Detail: Key (sku)=(LAN-1)", sqlState);
        return new DataIntegrityViolationException("could not execute statement",
                new RuntimeException("wrapped like Hibernate's ConstraintViolationException", sqlException));
    }

    private static ErrorResponse body(ResponseEntity<Object> response) {
        return (ErrorResponse) response.getBody();
    }

    @Test
    void aUniqueViolation_isAConflict_withoutDatabaseDetails() {
        ResponseEntity<Object> response = handler.handleDataIntegrityViolation(violation("23505"));

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(body(response).code()).isEqualTo("CONFLICT");
        assertThat(body(response).message()).doesNotContain("uq_", "LAN-1");
    }

    // 23514 check_violation, 23503 foreign_key_violation, 23502 not_null_violation: the service should never let
    // such data through, so these are bugs.
    @Test
    void otherConstraintViolations_areUnexpectedErrors() {
        for (String sqlState : new String[] {"23514", "23503", "23502"}) {
            ResponseEntity<Object> response = handler.handleDataIntegrityViolation(violation(sqlState));

            assertThat(response.getStatusCode().value()).isEqualTo(500);
            assertThat(body(response).code()).isEqualTo("INTERNAL_ERROR");
            assertThat(body(response).message()).doesNotContain("uq_", "LAN-1");
        }
    }

    @Test
    void aViolationWithoutAnSqlException_isAnUnexpectedError() {
        ResponseEntity<Object> response = handler.handleDataIntegrityViolation(
                new DataIntegrityViolationException("no cause"));

        assertThat(response.getStatusCode().value()).isEqualTo(500);
    }
}
