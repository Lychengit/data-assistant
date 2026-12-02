package com.djzy.assistant.iface.doctor.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.djzy.assistant.common.api.ApiEnvelope;
import jakarta.validation.Valid;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestBody;

class RegisteredRouteCatalogTest {
    record Args(String value) {}
    static class Handlers {
        void valid(@Valid @RequestBody ApiEnvelope<Args> body) {}
        void noValidation(@RequestBody ApiEnvelope<Args> body) {}
        void wrongEnvelope(@Valid @RequestBody List<Args> body) {}
    }

    @Test
    void 仅接受带级联校验的真实网关信封() throws Exception {
        assertEquals(Args.class, RegisteredRouteCatalog.argsTypeOf(
                Handlers.class.getDeclaredMethod("valid", ApiEnvelope.class)));
        assertThrows(IllegalStateException.class, () -> RegisteredRouteCatalog.argsTypeOf(
                Handlers.class.getDeclaredMethod("noValidation", ApiEnvelope.class)));
        assertThrows(IllegalStateException.class, () -> RegisteredRouteCatalog.argsTypeOf(
                Handlers.class.getDeclaredMethod("wrongEnvelope", List.class)));
    }
}
