package com.example.hms.exception;

import com.example.hms.i18n.TestMessageSources;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validation;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.ServletWebRequest;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D4230 (r81), item 3: a refused request parameter ({@code ?size=101}) was named after the Java method that
 * declares it ({@code listPayments.size}). The refusal is keyed on the parameter itself, for every endpoint, since
 * every method-parameter violation goes through the one handler.
 */
@DisplayName("A refused request parameter is named by itself, never by its Java method")
class MethodParameterRefusalPathTest {

    /** Stands for any controller with a paged list. */
    static class Pages {
        @SuppressWarnings("unused")
        public void listPayments(@Max(100) Integer size, @Min(0) Integer page) {
            // the parameters are what is validated
        }
    }

    @AfterEach
    void reset() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void theParameterNameIsTheKey() throws NoSuchMethodException {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        handler.setMessageSource(TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.FRENCH);
        Method method = Pages.class.getMethod("listPayments", Integer.class, Integer.class);
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var violations = factory.getValidator().forExecutables()
                .validateParameters(new Pages(), method, new Object[] {101, -1});
            assertThat(violations).hasSize(2);
            var body = (Map<?, ?>) handler.handleConstraintViolation(new ConstraintViolationException(violations),
                new ServletWebRequest(new MockHttpServletRequest())).getBody();
            var fields = (Map<?, ?>) body.get("fieldErrors");
            assertThat(fields.keySet().stream().map(Object::toString).toList())
                .containsExactlyInAnyOrder("size", "page")
                .noneMatch(key -> key.contains("listPayments"));
        }
    }

    @Test
    void aBeanPathIsLeftToTheBeanRules() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var violation = factory.getValidator().validate(new ValidationWordingGuardTest.Input()).iterator().next();
            assertThat(GlobalExceptionHandler.parameterPath(violation.getPropertyPath())).isNull();
        }
    }
}
