package com.store.traveltools.admin.dto;

import com.store.traveltools.admin.AdminCredentials;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.Retention;
import java.lang.annotation.Target;

import static java.lang.annotation.ElementType.FIELD;
import static java.lang.annotation.ElementType.PARAMETER;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

// Bean Validation constraint for a new admin password, applying AdminCredentials' password rules. A null
// value is valid here (combine with @NotNull), as with the built-in constraints.
@Target({FIELD, PARAMETER})
@Retention(RUNTIME)
@Constraint(validatedBy = AdminPassword.Validator.class)
public @interface AdminPassword {

    String message() default "Password does not meet the requirements.";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<AdminPassword, String> {

        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            if (value == null) {
                return true;
            }
            return AdminCredentials.passwordProblem(value)
                    .map(problem -> {
                        // Report the specific reason instead of the generic default message.
                        context.disableDefaultConstraintViolation();
                        context.buildConstraintViolationWithTemplate(problem).addConstraintViolation();
                        return false;
                    })
                    .orElse(true);
        }
    }
}
