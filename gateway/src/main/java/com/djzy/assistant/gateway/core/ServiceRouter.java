package com.djzy.assistant.gateway.core;

import com.djzy.assistant.common.api.ApiDescriptor;
import com.djzy.assistant.common.api.ApiRoute;
import com.djzy.assistant.common.api.EndpointCatalogProtocol;
import com.djzy.assistant.gateway.config.GatewayProperties;
import java.net.URI;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * G2 服务路由（§20.3）：按可信服务名走内网 DNS / docker-compose 服务名。
 * 新入口的路由由已授权的代码元数据提供，旧入口来自精确匹配的注册行；不使用模型自填的目标地址。
 *
 * <p>路径形态由 {@link ApiRoute} 在构造时校验（{@code ..}、{@code //}、{@code ?} 一律拒绝），
 * 服务名仍在这里做白名单校验——它会被填进主机名，比路径更危险。
 */
public final class ServiceRouter {

    /** 服务名白名单形态：杜绝用服务名拼出别的主机或路径（防注入）。 */
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}");

    private final String baseUrlTemplate;
    private final Map<String, String> serviceBaseUrls;

    public ServiceRouter(GatewayProperties properties) {
        this.baseUrlTemplate = properties.getServiceBaseUrlTemplate();
        this.serviceBaseUrls = Map.copyOf(properties.getServiceBaseUrls());
    }

    public ServiceRouter(String baseUrlTemplate) {
        this.baseUrlTemplate = baseUrlTemplate;
        this.serviceBaseUrls = Map.of();
    }

    public URI uriFor(ApiDescriptor descriptor) {
        if (descriptor == null) {
            throw new IllegalArgumentException("缺少接口元数据");
        }
        ApiRoute route = descriptor.route();
        String base = baseFor(route.service());
        return URI.create(base + route.httpPath());
    }

    public URI fieldOptionsUriFor(ApiDescriptor descriptor) {
        return URI.create(baseFor(descriptor.service()) + EndpointCatalogProtocol.OPTIONS_PATH);
    }

    public URI summariesUriFor(ApiDescriptor descriptor) {
        return URI.create(baseFor(descriptor.service()) + EndpointCatalogProtocol.SUMMARIES_PATH);
    }

    public URI detailsUriFor(ApiDescriptor descriptor) {
        String code = descriptor.endpointCode();
        if (code == null || !code.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}"))
            throw new IllegalArgumentException("缺少合法接口编码");
        return URI.create(baseFor(descriptor.service()) + EndpointCatalogProtocol.DETAILS_PATH + "/" + code);
    }

    // 优先用按服务名配置的地址，否则走服务发现使用的地址模板。接口参数不参与选主机。
    private String baseFor(String service) {
        String name = requireSafe(service, "服务名");
        String base = serviceBaseUrls.getOrDefault(name, baseUrlTemplate.replace("{service}", name));
        URI uri = URI.create(base);
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("服务地址必须是有效的 HTTP(S) 地址");
        }
        return base;
    }

    private static String requireSafe(String value, String what) {
        if (value == null || !SAFE_SEGMENT.matcher(value).matches()) {
            throw new IllegalArgumentException(what + "非法：" + value);
        }
        return value;
    }
}
