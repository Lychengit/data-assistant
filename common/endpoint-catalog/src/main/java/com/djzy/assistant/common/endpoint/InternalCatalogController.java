package com.djzy.assistant.common.endpoint;

import com.djzy.assistant.common.api.EndpointCatalogProtocol;
import java.util.List;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** 网关获取本服务的代码生成元数据；路径位于服务间签名过滤范围内。 */
@RestController
@Import(ResponseFieldAdvice.class)
public class InternalCatalogController {
    private final RegisteredRouteCatalog catalog;

    public InternalCatalogController(RegisteredRouteCatalog catalog) {
        this.catalog = catalog;
    }

    @GetMapping(EndpointCatalogProtocol.SUMMARIES_PATH)
    public List<Summary> summaries() {
        return catalog.metadataSnapshot().stream().map(item -> new Summary(item.code(), item.name(), item.summary(),
                item.whenToUse(), item.whenNotToUse(), item.service(), item.httpMethod(), item.httpPath(), item.write(), item.analysisSource(),
                item.confirmation(), item.metadataVersion(), EndpointCatalogProtocol.optionFields(item.paramSchema()))).toList();
    }

    @GetMapping(EndpointCatalogProtocol.DETAILS_PATH + "/{code:.+}")
    public ResponseEntity<RegisteredRouteCatalog.EndpointMetadata> details(@PathVariable String code) {
        return catalog.metadata(code).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    public record Summary(String code, String name, String summary, List<String> whenToUse, List<String> whenNotToUse,
            String service, String httpMethod, String httpPath, boolean write, boolean analysisSource,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            com.djzy.assistant.common.api.ConfirmationPolicy confirmation, String metadataVersion,
            List<String> optionFields) {}
}
