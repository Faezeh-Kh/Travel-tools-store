package com.store.traveltools.common.exception;

// A request that is well-formed but fails a check only the service can make (e.g. a wrong current
// password). Reported like a Bean Validation failure: 400 VALIDATION_ERROR with the field's message.
public class FieldValidationException extends RuntimeException {

    private final String field;

    public FieldValidationException(String field, String message) {
        super(message);
        this.field = field;
    }

    public String getField() {
        return field;
    }
}
