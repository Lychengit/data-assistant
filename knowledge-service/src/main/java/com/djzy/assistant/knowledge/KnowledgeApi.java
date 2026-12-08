package com.djzy.assistant.knowledge;

import com.djzy.assistant.common.api.ApiEnvelope;
import com.djzy.assistant.common.api.ApiKind;
import com.fasterxml.jackson.databind.JsonNode;
import com.djzy.assistant.common.endpoint.AgentEndpoint;
import com.djzy.assistant.common.endpoint.AgentField;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class KnowledgeApi {
    private final JdbcTemplate jdbc;
    private final LightRagClient lightrag;
    private final PageIndexClient pageindex;
    private final KnowledgeSearchMapper search;
    public KnowledgeApi(JdbcTemplate jdbc, LightRagClient lightrag, PageIndexClient pageindex, KnowledgeSearchMapper search) { this.jdbc = jdbc; this.lightrag=lightrag; this.pageindex=pageindex; this.search=search; }

    @PostMapping("/knowledge/libraries")
    @AgentEndpoint(code="knowledge.libraries", name="可访问的知识库", summary="查询当前用户有权限访问的知识库及其已配置检索能力。",
            whenToUse="需要选择知识库或了解其配置的检索能力时", sideEffect=ApiKind.READ)
    public LibraryResult list(@Valid @RequestBody ApiEnvelope<Args> request) {
        List<Library> libraries = jdbc.query("""
            SELECT DISTINCT k.code, k.name, k.description, k.relation_enabled, k.document_enabled
              FROM knowledge_library k
              JOIN knowledge_library_role kr ON kr.library_code = k.code
              JOIN sys_user_role ur ON ur.role_id = kr.role_id
              JOIN sys_user u ON u.id = ur.user_id
             WHERE u.username = ? AND u.status = 'active' AND k.enabled = TRUE
             ORDER BY k.code
            """, (rs, row) -> {
                List<String> capabilities = new ArrayList<>();
                if (rs.getBoolean("relation_enabled")) capabilities.add("relation");
                if (rs.getBoolean("document_enabled")) capabilities.add("document");
                List<String> implemented = new ArrayList<>();
                if(rs.getBoolean("relation_enabled")) implemented.add("relation");
                if(rs.getBoolean("document_enabled")) implemented.add("document");
                return new Library(rs.getString("code"), rs.getString("name"), rs.getString("description"), capabilities, implemented);
            }, request.caller().userId());
        return new LibraryResult(libraries);
    }
    @PostMapping("/knowledge/search")
    @AgentEndpoint(code="knowledge.search", name="知识库资料检索", summary="在有权访问的知识库中检索带原文件来源的证据。",
            whenToUse="需要根据已入库资料查找相关证据时", sideEffect=ApiKind.READ)
    public SearchResult search(@Valid @RequestBody ApiEnvelope<SearchArgs> request) {
        SearchArgs args=request.args();
        if(args==null || args.libraryCode()==null || args.libraryCode().isBlank() || args.query()==null || args.query().isBlank())
            throw new IllegalArgumentException("缺少知识库或查询内容");
        String capability=args.capability()==null || args.capability().isBlank() ? "relation" : args.capability();
        if (!"relation".equals(capability) && !"document".equals(capability))
            throw new IllegalArgumentException("该检索能力尚未接入");
        requireAccess(request.caller().userId(),args.libraryCode(),capability);
        JsonNode result;
        if("document".equals(capability)) {
            result=pageindex.invoke("/internal/search",Map.of("library",args.libraryCode(),"query",args.query()),Duration.ofMinutes(2));
        } else result=lightrag.invoke("/internal/search",Map.of("library",args.libraryCode(),"query",args.query()),Duration.ofMinutes(2));
        String resultStatus=result.path("status").asText();
        // Long-running retrieval must not use an authorization decision made before access was revoked.
        requireAccess(request.caller().userId(),args.libraryCode(),capability);
        JsonNode retrieval="relation".equals(capability) && result.path("retrieval").isObject() ? result.path("retrieval") : null;
        if("no_results".equals(resultStatus)) return new SearchResult("no_results","none",List.of(),
                "本次检索没有找到可核对的原文",null,0,List.of(),List.of(),retrieval);
        if(!"success".equals(resultStatus) || !result.path("chunks").isArray()) throw new IllegalStateException("检索结果无效");
        Map<String,Optional<Source>> sourceCache=new HashMap<>();
        Set<Evidence> evidence = new LinkedHashSet<>();
        Map<String,Evidence> chunksById = new HashMap<>();
        boolean missingSource=false;
        for(JsonNode chunk:result.path("chunks")) {
            var excerpt = evidence(chunk, args.libraryCode(), capability, sourceCache, evidence.size()+1);
            if (excerpt.isEmpty()) { missingSource=true; continue; }
            String chunkId = chunk.path("chunkId").asText();
            if (!chunkId.isBlank() && chunksById.putIfAbsent(chunkId, excerpt.get()) != null) continue;
            evidence.add(excerpt.get());
        }
        String judgment=null;
        int observedCount=0;
        if("document".equals(capability)) {
            boolean valid=result.path("traceComplete").asBoolean(false) && result.path("observedSources").isArray();
            var observed=new java.util.HashSet<String>();
            for(JsonNode item:result.path("observedSources")) {
                var ref=source(item.asText(),args.libraryCode(),capability,sourceCache);
                if(ref.isEmpty()) valid=false; else observed.add(item.asText());
            }
            observedCount=observed.size();
            if(valid && !missingSource) {
                if(result.path("judgment").isTextual() && !result.path("judgment").asText().isBlank()) judgment=result.path("judgment").asText();
            } else missingSource=true;
        }
        List<GraphEntity> entities=new ArrayList<>();
        List<GraphRelation> relations=new ArrayList<>();
        if("relation".equals(capability)) {
            int nextId = evidence.size()+1;
            for (JsonNode chunk : result.path("supportingChunks")) {
                String chunkId = chunk.path("chunkId").asText();
                if (chunkId.isBlank() || chunksById.containsKey(chunkId)) continue;
                var excerpt = evidence(chunk, args.libraryCode(), capability, sourceCache, nextId++);
                excerpt.ifPresent(value -> chunksById.put(chunkId, value));
            }
            for(JsonNode item:result.path("entities")) {
                var links=graphLinks(item,args.libraryCode(),sourceCache,chunksById);
                if(links.isEmpty()) {missingSource=true;continue;}
                evidence.addAll(links.get().excerpts());
                entities.add(new GraphEntity(item.path("name").asText(),item.path("entityType").asText(""),
                        item.path("description").asText(""),links.get().sources(),links.get().evidenceIds()));
            }
            for(JsonNode item:result.path("relations")) {
                var links=graphLinks(item,args.libraryCode(),sourceCache,chunksById);
                if(links.isEmpty()) {missingSource=true;continue;}
                evidence.addAll(links.get().excerpts());
                relations.add(new GraphRelation(item.path("sourceEntity").asText(),item.path("targetEntity").asText(),
                        item.path("description").asText(""),item.path("keywords").asText(""),
                        item.path("weight").isNumber()?item.path("weight").doubleValue():null,
                        links.get().sources(),links.get().evidenceIds()));
            }
        }
        boolean hasResult=judgment!=null || !evidence.isEmpty();
        String status=missingSource ? (hasResult?"partial":"source_unavailable") : (hasResult?"success":"no_results");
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
        return new SearchResult(status,evidenceStatus,List.copyOf(evidence),note,judgment,observedCount,entities,relations,retrieval);
    }
    private void requireAccess(String user,String library,String capability) {
        if(!search.allowed(user,library,capability)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"知识库不可用或无权访问");
    }
    private Optional<Source> source(String raw,String library,String capability,Map<String,Optional<Source>> cache) {
        if(!raw.matches("doc_[a-f0-9]{32}")) return Optional.empty();
        return cache.computeIfAbsent(raw,key->{
            String h=key.substring(4);
            UUID id=UUID.fromString(h.substring(0,8)+"-"+h.substring(8,12)+"-"+h.substring(12,16)+"-"+h.substring(16,20)+"-"+h.substring(20));
            String name=search.currentSourceName(id,library,capability);
            return name==null ? Optional.empty() : Optional.of(new Source(id,name,"/sources/"+id));
        });
    }
    private Optional<Evidence> evidence(JsonNode chunk, String library, String capability,
            Map<String,Optional<Source>> cache, int id) {
        String content = chunk.path("content").isTextual() ? chunk.path("content").asText() : "";
        if (content.isBlank()) return Optional.empty();
        JsonNode number = chunk.path("page");
        Integer page = number.isIntegralNumber() && number.canConvertToInt() && number.asInt()>0 ? number.asInt() : null;
        String referenceId = chunk.path("referenceId").isTextual() ? chunk.path("referenceId").asText() : null;
        return source(chunk.path("source").asText(),library,capability,cache)
                .map(s -> new Evidence(content,library,s.documentId(),s.fileName(),s.sourceUrl(),page,referenceId,"e"+id));
    }

    private Optional<GraphLinks> graphLinks(JsonNode item, String library, Map<String,Optional<Source>> cache,
            Map<String,Evidence> chunksById) {
        if (!item.path("sourcesComplete").asBoolean(false) || !item.path("sources").isArray()
                || item.path("sources").isEmpty() || !item.path("evidenceChunkIds").isArray()) return Optional.empty();
        Set<Source> refs = new LinkedHashSet<>();
        for(JsonNode value:item.path("sources")) {
            var ref=source(value.asText(),library,"relation",cache);
            if(ref.isEmpty()) return Optional.empty();
            refs.add(ref.get());
        }
        Set<Evidence> excerpts = new LinkedHashSet<>();
        for (JsonNode value : item.path("evidenceChunkIds")) {
            Evidence excerpt = chunksById.get(value.asText());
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
            @NotBlank @AgentField(description="当前用户有权访问并已启用所选能力的知识库编码") String libraryCode,
            @NotBlank @Size(max=4000) @AgentField(description="需要查找的自然语言问题") String query,
            @AgentField(description="从知识库启用的能力中选择 relation（实体关系）或 document（文档结构）；省略时使用 relation") String capability) {}
    public record Source(UUID documentId,String fileName,String sourceUrl) {}
    public record Evidence(String content,String libraryCode,UUID documentId,String fileName,String sourceUrl,Integer page,
                           String referenceId,String evidenceId) {}
    public record GraphEntity(String name,String entityType,String description,List<Source> sources,List<String> evidenceIds) {}
    public record GraphRelation(String sourceEntity,String targetEntity,String description,String keywords,Double weight,
                                List<Source> sources,List<String> evidenceIds) {}
    public record SearchResult(String status,String evidenceStatus,List<Evidence> rows,String note,String judgment,int observedCount,
                               List<GraphEntity> entities,List<GraphRelation> relations,JsonNode retrieval) {}
    public record LibraryResult(List<Library> rows) {}
    public record Args() {}
    public record Library(String code, String name, String description, List<String> configuredCapabilities, List<String> implementedCapabilities) {}
}
