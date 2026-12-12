package com.djzy.assistant.knowledge;

import com.djzy.assistant.common.api.ApiEnvelope;
import com.djzy.assistant.common.api.ApiKind;
import com.fasterxml.jackson.databind.JsonNode;
import com.djzy.assistant.common.endpoint.AgentEndpoint;
import com.djzy.assistant.common.endpoint.AgentField;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class KnowledgeApi {
    private final LightRagClient lightrag;
    private final PageIndexClient pageindex;
    private final KnowledgeSearchMapper search;
    public KnowledgeApi(LightRagClient lightrag, PageIndexClient pageindex, KnowledgeSearchMapper search) {
        this.lightrag = lightrag;
        this.pageindex = pageindex;
        this.search = search;
    }

    @PostMapping("/knowledge/libraries")
    @AgentEndpoint(code="knowledge.libraries", name="可访问的知识库", summary="查询当前用户有权限访问的知识库及其已配置检索能力。",
            whenToUse="需要选择知识库或了解其配置的检索能力时", sideEffect=ApiKind.READ,
            requestType=Args.class, responseType=LibraryResult.class)
    public LibraryResult list(@Valid @RequestBody ApiEnvelope<Args> request) {
        // 通过当前身份查询角色能访问的知识库，再组装模型可选择的能力编码。
        List<Library> libraries = search.listLibraries(request.caller().userId()).stream().map(row -> {
            List<String> capabilities = new ArrayList<>();
            if (row.relationEnabled()) capabilities.add("relation");
            if (row.documentEnabled()) capabilities.add("document");
            return new Library(row.code(), row.name(), row.description(), capabilities, List.copyOf(capabilities));
        }).toList();
        return new LibraryResult(libraries);
    }
    @PostMapping("/knowledge/search")
    @AgentEndpoint(code="knowledge.search", name="知识库资料检索", summary="在有权访问的知识库中检索带原文件来源的证据。",
            whenToUse="需要根据已入库资料查找相关证据时", sideEffect=ApiKind.READ,
            requestType=SearchArgs.class, responseType=SearchResult.class)
    public SearchResult search(@Valid @RequestBody ApiEnvelope<SearchArgs> request) {
        SearchArgs args=request.args();
        if(args==null || args.libraryCode()==null || args.libraryCode().isBlank() || args.query()==null || args.query().isBlank())
            throw new IllegalArgumentException("缺少知识库或查询内容");
        String user = request.caller().userId();
        String library = args.libraryCode();
        String capability = args.capability();
        if (capability == null || capability.isBlank()) {
            var configuration = search.visibleLibrary(user, library);
            if (configuration == null) throw forbidden();
            // 单能力库使用已配置的能力，双能力库沿用旧的关系检索默认值。
            if (configuration.relationEnabled()) capability = "relation";
            else if (configuration.documentEnabled()) capability = "document";
            else return new SearchResult("capability_unavailable", "unavailable", List.of(),
                    "该知识库尚未启用检索能力", null, 0, List.of(), List.of(), null, null, null);
        }
        if (!"relation".equals(capability) && !"document".equals(capability))
            throw new IllegalArgumentException("该检索能力尚未接入");
        // 文档定位和关系检索分别调用对应组件，两个路径共用来源和权限核验。
        requireAccess(user, library, capability);
        PageIndexClient.SearchResult document = null;
        LightRagClient.SearchResult relation = null;
        try {
            if ("document".equals(capability)) {
                document = pageindex.search(library, args.query());
            } else {
                relation = lightrag.search(library, args.query());
            }
        } catch (SearchPayload.InvalidResponse e) {
            // 返回契约无效时也先核对检索期间是否撤权。
            requireAccess(user, library, capability);
            throw e;
        }
        requireAccess(user, library, capability);
        // 远程检索后再次核对授权，接下来只给模型提供已经过核对的证据。
        SearchPayload payload = document != null ? document.payload() : relation.payload();
        JsonNode retrieval = relation != null ? relation.retrieval() : null;
        Boolean excerptLimited = document == null ? null : document.excerptLimited();
        if (!payload.hasResults()) return new SearchResult("no_results","none",List.of(),
                "本次检索没有找到可核对的原文",null,0,List.of(),List.of(),retrieval,capability,excerptLimited);
        Map<String,Optional<Source>> sourceCache=new HashMap<>();
        Set<Evidence> evidence = new LinkedHashSet<>();
        Map<String,Evidence> chunksById = new HashMap<>();
        boolean missingSource=false;
        for (var chunk : payload.chunks()) {
            var excerpt = evidence(chunk, library, capability, sourceCache, evidence.size()+1);
            if (excerpt.isEmpty()) { missingSource=true; continue; }
            String chunkId = chunk.chunkId();
            if (!chunkId.isBlank() && chunksById.putIfAbsent(chunkId, excerpt.get()) != null) continue;
            evidence.add(excerpt.get());
        }
        String judgment=null;
        int observedCount=0;
        if (document != null) {
            boolean valid = document.traceComplete();
            Set<String> observed = new HashSet<>();
            // PageIndex 的判断需要用真实读取过的来源支撑。任何来源未通过核对，都会影响判断能否交付。
            for (String sourceId : document.observedSources()) {
                if (source(sourceId, library, capability, sourceCache).isEmpty()) {
                    valid = false;
                } else {
                    observed.add(sourceId);
                }
            }
            observedCount=observed.size();
            if (valid && !missingSource) {
                judgment = document.judgment();
            } else missingSource=true;
        }
        List<GraphEntity> entities=new ArrayList<>();
        List<GraphRelation> relations=new ArrayList<>();
        if (relation != null) {
            int nextId = evidence.size()+1;
            for (var chunk : relation.supportingChunks()) {
                String chunkId = chunk.chunkId();
                if (chunkId.isBlank() || chunksById.containsKey(chunkId)) continue;
                var excerpt = evidence(chunk, library, capability, sourceCache, nextId++);
                excerpt.ifPresent(value -> chunksById.put(chunkId, value));
            }
            // 实体和关系同样需要可访问的来源以及原文片段，仅有组件说明无法作为原文证据。
            for (var item : relation.entities()) {
                var links = graphLinks(item.references(), library, sourceCache, chunksById);
                if(links.isEmpty()) {missingSource=true;continue;}
                evidence.addAll(links.get().excerpts());
                entities.add(new GraphEntity(item.name(), item.type(), item.description(),
                        links.get().sources(), links.get().evidenceIds()));
            }
            for (var item : relation.relations()) {
                var links = graphLinks(item.references(), library, sourceCache, chunksById);
                if(links.isEmpty()) {missingSource=true;continue;}
                evidence.addAll(links.get().excerpts());
                relations.add(new GraphRelation(item.sourceEntity(), item.targetEntity(), item.description(),
                        item.keywords(), item.weight(), links.get().sources(), links.get().evidenceIds()));
            }
        }
        boolean hasResult=judgment!=null || !evidence.isEmpty();
        String status = hasResult ? (missingSource || Boolean.TRUE.equals(excerptLimited) ? "partial" : "success")
                : (missingSource ? "source_unavailable" : "no_results");
        // 区分有正文、仅组件判断、来源无法核对和无结果，供外层 Agent 决定是否继续检索。
        String evidenceStatus = !evidence.isEmpty() ? "available"
                : judgment != null ? "judgment_only"
                : missingSource ? "unavailable" : "none";
        String note = switch (evidenceStatus) {
            case "available" -> missingSource ? "部分来源未通过核对，请依据已返回的原文片段作答"
                    : "组件判断和图谱描述为模型生成，请核对原文片段";
            case "judgment_only" -> "本次仅返回组件判断，尚无可引用原文。请继续查找，证据不足时说明不知道";
            case "unavailable" -> "本次未取得可核对的原文，部分来源或对应片段无法验证";
            default -> "本次检索没有找到可核对的原文";
        };
        if (Boolean.TRUE.equals(excerptLimited)) note += "。部分片段达到本次摘录预算，完整内容可由已核对的来源 URL 查看";
        return new SearchResult(status,evidenceStatus,List.copyOf(evidence),note,judgment,observedCount,entities,relations,retrieval,capability,excerptLimited);
    }
    private void requireAccess(String user,String library,String capability) {
        if(!search.allowed(user,library,capability)) throw forbidden();
    }
    private static ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN,"知识库不可用或无权访问");
    }
    private Optional<Source> source(String raw,String library,String capability,Map<String,Optional<Source>> cache) {
        if(!raw.matches("doc_[a-f0-9]{32}")) return Optional.empty();
        return cache.computeIfAbsent(raw,key->{
            String h=key.substring(4);
            UUID id=UUID.fromString(h.substring(0,8)+"-"+h.substring(8,12)+"-"+h.substring(12,16)+"-"+h.substring(16,20)+"-"+h.substring(20));
            // 内部文档号必须属于当前知识库的有效版本和检索能力，才能生成原文 URL。
            String name=search.currentSourceName(id,library,capability);
            return name==null ? Optional.empty() : Optional.of(new Source(id,name,"/sources/"+id));
        });
    }
    private Optional<Evidence> evidence(SearchPayload.Chunk chunk, String library, String capability,
            Map<String,Optional<Source>> cache, int id) {
        if (chunk.content().isBlank()) return Optional.empty();
        return source(chunk.source(), library, capability, cache)
                .map(s -> new Evidence(chunk.content(), library, s.documentId(), s.fileName(), s.sourceUrl(),
                        chunk.page(), chunk.referenceId(), "e"+id));
    }

    private Optional<GraphLinks> graphLinks(LightRagClient.References references, String library, Map<String,Optional<Source>> cache,
            Map<String,Evidence> chunksById) {
        if (!references.complete()) return Optional.empty();
        Set<Source> refs = new LinkedHashSet<>();
        for (String sourceId : references.sources()) {
            var ref = source(sourceId, library, "relation", cache);
            if(ref.isEmpty()) return Optional.empty();
            refs.add(ref.get());
        }
        Set<Evidence> excerpts = new LinkedHashSet<>();
        for (String chunkId : references.evidenceChunkIds()) {
            Evidence excerpt = chunksById.get(chunkId);
            if (excerpt == null) return Optional.empty();
            excerpts.add(excerpt);
        }
        Set<UUID> sourceIds = refs.stream().map(Source::documentId).collect(Collectors.toSet());
        Set<UUID> evidenceSources = excerpts.stream().map(Evidence::documentId).collect(Collectors.toSet());
        return sourceIds.equals(evidenceSources) ? Optional.of(new GraphLinks(List.copyOf(refs),List.copyOf(excerpts)))
                : Optional.empty();
    }

    private record GraphLinks(List<Source> sources, List<Evidence> excerpts) {
        List<String> evidenceIds() { return excerpts.stream().map(Evidence::evidenceId).toList(); }
    }
    public record SearchArgs(
            @NotBlank @AgentField(description="当前用户有权访问并已启用所选能力的知识库编码", source="knowledge.libraries.rows[].code") String libraryCode,
            @NotBlank @Size(max=4000) @AgentField(description="需要查找的自然语言问题") String query,
            @AgentField(description="选择目标库启用的 relation（实体关系）或 document（文档结构）。省略时单能力库使用该能力，双能力库默认 relation",
                    source="knowledge.libraries.rows[].configuredCapabilities（与 libraryCode 取自同一行）") String capability) {}
    public record Source(UUID documentId,String fileName,String sourceUrl) {}
    public record Evidence(String content,String libraryCode,UUID documentId,String fileName,String sourceUrl,Integer page,
                           String referenceId,String evidenceId) {}
    public record GraphEntity(String name,String entityType,String description,List<Source> sources,List<String> evidenceIds) {}
    public record GraphRelation(String sourceEntity,String targetEntity,String description,String keywords,Double weight,
                                List<Source> sources,List<String> evidenceIds) {}
    public record SearchResult(
            @AgentField(description="检索执行结果：success、partial、no_results、source_unavailable 或 capability_unavailable") String status,
            @AgentField(description="证据状态：available 有原文；judgment_only 仅组件判断；none 未找到；unavailable 无法核对")
            String evidenceStatus,
            @AgentField(description="通过当前授权及资料版本校验的原文片段，引用其中的 sourceUrl") List<Evidence> rows,
            String note,
            @AgentField(description="检索组件的判断，须结合原文核对") String judgment,
            @AgentField(description="PageIndex 查阅后通过核验的文档数，包括目录浏览") int observedCount,
            @AgentField(description="关系检索的实体，按 evidenceIds 核对原文") List<GraphEntity> entities,
            @AgentField(description="关系检索的关联，按 evidenceIds 核对原文") List<GraphRelation> relations,
            @AgentField(description="检索组件的扩展元数据，字段随组件版本变化") JsonNode retrieval,
            @AgentField(description="实际采用的检索能力；未启用任何检索能力时为空") String usedCapability,
            @AgentField(description="是否因 PageIndex 摘录预算而裁剪了原文。空值表示组件未报告这个信息") Boolean excerptLimited) {}
    public record LibraryResult(List<Library> rows) {}
    public record Args() {}
    public record Library(String code, String name, String description,
            @AgentField(description="管理员为此知识库配置的能力，实际检索时仍需检查索引和证据") List<String> configuredCapabilities,
            @AgentField(description="已在服务接入的检索能力，索引和证据可用性以查询结果为准") List<String> implementedCapabilities) {}
}
