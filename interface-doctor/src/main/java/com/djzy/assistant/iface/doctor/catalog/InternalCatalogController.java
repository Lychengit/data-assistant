package com.djzy.assistant.iface.doctor.catalog;

import com.djzy.assistant.common.api.EndpointCatalogProtocol;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 网关获取本服务的代码生成元数据；路径位于服务间签名过滤范围内。 */
@RestController
public class InternalCatalogController {
    public static final String PATH = EndpointCatalogProtocol.CATALOG_PATH;
    private final RegisteredRouteCatalog catalog;

    public InternalCatalogController(RegisteredRouteCatalog catalog) {
        this.catalog = catalog;
    }

    @GetMapping(PATH)
    public List<RegisteredRouteCatalog.EndpointMetadata> snapshot() {
        return catalog.metadataSnapshot();
    }
}
