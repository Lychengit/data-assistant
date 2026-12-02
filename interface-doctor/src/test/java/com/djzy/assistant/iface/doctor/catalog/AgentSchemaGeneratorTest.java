package com.djzy.assistant.iface.doctor.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AgentSchemaGeneratorTest {
    enum Choice { FIRST, SECOND }
    record Child(@NotBlank @JsonProperty("display_name") String name) {}
    record Input(@jakarta.validation.Valid @Size(min = 1, max = 3) List<Child> children, Choice choice,
                 @Max(20) int limit, Map<String, String> labels, @JsonIgnore String hidden) {}
    record Recursive(Recursive next) {}

    @SuppressWarnings("unchecked")
    @Test
    void generatesNestedRecordsCollectionsEnumsAndValidationFromCode() {
        Map<String, Object> generated = AgentSchemaGenerator.generate(Input.class);
        Map<String, Map<String, Object>> fields = (Map<String, Map<String, Object>>) generated.get("properties");
        assertTrue(!generated.containsKey("required"), "未声明必填的 primitive 字段不能仅凭类型标为必填");
        assertEquals(List.of("array", "null"), fields.get("children").get("type"));
        assertEquals(1, fields.get("children").get("minItems"));
        assertEquals(3, fields.get("children").get("maxItems"));
        Map<String, Object> child = (Map<String, Object>) fields.get("children").get("items");
        assertEquals(List.of("display_name"), child.get("required"));
        assertEquals(java.util.Arrays.asList("FIRST", "SECOND", null), fields.get("choice").get("enum"));
        assertEquals(20L, fields.get("limit").get("maximum"));
        assertEquals(Map.of("type", List.of("string", "null")), fields.get("labels").get("additionalProperties"));
        assertTrue(!fields.containsKey("hidden"));
        assertThrows(UnsupportedOperationException.class, () -> fields.clear());
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var invalid = new Input(List.of(new Child("")), Choice.FIRST, 1, Map.of(), null);
            assertTrue(factory.getValidator().validate(invalid).stream()
                    .anyMatch(violation -> violation.getPropertyPath().toString().contains("name")),
                    "生成嵌套必填约束时，实际 Bean Validation 也必须执行级联校验");
        }
    }

    @Test
    void recursiveAndUnsupportedTypesFailClosed() {
        assertThrows(IllegalArgumentException.class, () -> AgentSchemaGenerator.generate(Recursive.class));
        record Unsupported(Object value) {}
        assertThrows(IllegalArgumentException.class, () -> AgentSchemaGenerator.generate(Unsupported.class));
        record Binary(byte[] value) {}
        assertThrows(IllegalArgumentException.class, () -> AgentSchemaGenerator.generate(Binary.class));
        record ConstrainedItems(List<@jakarta.validation.constraints.NotNull String> values) {}
        assertThrows(IllegalArgumentException.class, () -> AgentSchemaGenerator.generate(ConstrainedItems.class));
        record UnhandledConstraint(@jakarta.validation.constraints.Email String email) {}
        assertThrows(IllegalArgumentException.class, () -> AgentSchemaGenerator.generate(UnhandledConstraint.class));
        record StringMin(@jakarta.validation.constraints.Min(1) String amount) {}
        assertThrows(IllegalArgumentException.class, () -> AgentSchemaGenerator.generate(StringMin.class));
        record MissingCascade(Child child) {}
        assertThrows(IllegalArgumentException.class, () -> AgentSchemaGenerator.generate(MissingCascade.class));
    }

    @Test
    void nullableFieldsAndNonEmptyConstraintsFollowTheInputContract() {
        record Example(String optional, @NotBlank String text,
                       @jakarta.validation.constraints.NotEmpty List<String> items) {}
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> fields = (Map<String, Map<String, Object>>)
                AgentSchemaGenerator.generate(Example.class).get("properties");
        assertEquals(List.of("string", "null"), fields.get("optional").get("type"));
        assertEquals("string", fields.get("text").get("type"));
        assertEquals(1, fields.get("text").get("minLength"));
        assertEquals(1, fields.get("items").get("minItems"));
    }

    enum RenamedChoice { @JsonProperty("first") FIRST }
    enum ValueChoice {
        FIRST;
        @com.fasterxml.jackson.annotation.JsonValue public String value() { return "first"; }
    }

    record OutputItem(@JsonProperty("doctor_id") String doctorId, int count) {}
    record OutputResponse(List<OutputItem> rows) {}
    record DynamicOutput(List<Map<String, Object>> rows) {}

    @Test
    void generatesOutputFromDeclaredRecordsButDoesNotInventDynamicFields() throws Exception {
        var schema = AgentSchemaGenerator.generateOutput(OutputResponse.class);
        @SuppressWarnings("unchecked") var fields = (Map<String, Map<String, Object>>) schema.get("properties");
        @SuppressWarnings("unchecked") var items = (Map<String, Object>) fields.get("rows").get("items");
        @SuppressWarnings("unchecked") var itemFields = (Map<String, Object>) items.get("properties");
        assertTrue(itemFields.containsKey("doctor_id"));
        assertThrows(IllegalArgumentException.class, () -> AgentSchemaGenerator.generateOutput(DynamicOutput.class));
        assertEquals(null, RegisteredRouteCatalog.outputSchemaOf(OutputHandlers.class.getDeclaredMethod("dynamic")));
        assertEquals(schema, RegisteredRouteCatalog.outputSchemaOf(OutputHandlers.class.getDeclaredMethod("typed")));
    }

    static class OutputHandlers {
        public org.springframework.http.ResponseEntity<OutputResponse> typed() { return null; }
        public DynamicOutput dynamic() { return null; }
    }

    @Test
    void customJacksonEnumValuesAreRejectedInsteadOfReportingWrongNames() {
        record Renamed(RenamedChoice value) {}
        record ValueBased(ValueChoice value) {}
        assertThrows(IllegalArgumentException.class, () -> AgentSchemaGenerator.generate(Renamed.class));
        assertThrows(IllegalArgumentException.class, () -> AgentSchemaGenerator.generate(ValueBased.class));
    }
}
