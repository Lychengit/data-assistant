package com.djzy.assistant.management.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

@Service
public class KnowledgeDirectoryAdmin {
    private final KnowledgeDirectoryMapper sources;
    public KnowledgeDirectoryAdmin(KnowledgeDirectoryMapper sources) { this.sources=sources; }
    public record Input(String name,String rootPath,boolean enabled) {}
    public List<Map<String,Object>> list(String library) {
        if(sources.libraryCount(library)!=1) throw new IllegalArgumentException("知识库不存在");
        return sources.list(library);
    }
    public UUID create(String library,Input input,String user) {
        validate(input);
        if(sources.libraryCount(library)!=1) throw new IllegalArgumentException("知识库不存在");
        UUID id=UUID.randomUUID();
        sources.insert(id,library,input.name().trim(),input.rootPath().trim(),input.enabled(),user);
        return id;
    }
    public void update(String library,UUID id,Input input) {
        validate(input);
        if(sources.update(id,library,input.name().trim(),input.rootPath().trim(),input.enabled())!=1)
            throw new IllegalArgumentException("资料来源不存在");
    }
    public record Entry(String relativePath,long sizeBytes,long modifiedMillis,boolean supported,String state,String documentId) {}
    public List<Entry> compare(String library,UUID id,long revision,JsonNode scanned) {
        if(sources.currentRevision(library,id,revision)!=1) throw new DirectorySourceException("来源配置已变化，请重新扫描");
        var imported=new LinkedHashMap<String,Map<String,Object>>();
        for(var row:sources.imported(library,id,revision)) imported.put((String)row.get("relativePath"),row);
        List<Entry> result=new ArrayList<>();
        for(var item:scanned) {
            String relative=item.path("relativePath").asText();
            long size=item.path("sizeBytes").asLong(), modified=item.path("modifiedMillis").asLong();
            var previous=imported.remove(relative);
            String state="new", documentId=null;
            if(previous!=null) {
                documentId=(String)previous.get("documentId");
                Object oldModified=previous.get("modifiedMillis");
                boolean same=((Number)previous.get("sizeBytes")).longValue()==size && oldModified instanceof Number n && n.longValue()==modified;
                state="staged".equals(previous.get("versionState")) ? "pending" : same ? "observed" : "changed";
            }
            result.add(new Entry(relative,size,modified,item.path("supported").asBoolean(),state,documentId));
        }
        for(var previous:imported.values()) {
            String relative=(String)previous.get("relativePath"), lower=relative.toLowerCase(Locale.ROOT);
            Object modified=previous.get("modifiedMillis");
            result.add(new Entry(relative,((Number)previous.get("sizeBytes")).longValue(),modified instanceof Number n ? n.longValue() : 0,
                    lower.endsWith(".xmind") || lower.endsWith(".pdf") || lower.endsWith(".md") || lower.endsWith(".markdown"),
                    "missing",(String)previous.get("documentId")));
        }
        result.sort(java.util.Comparator.comparing(Entry::relativePath));
        return result;
    }
    public void requireReplacementMapping(String library,UUID id,long revision,String relative,UUID documentId) {
        if(relative==null || relative.isBlank() || documentId==null || sources.replacementMapping(library,id,revision,relative,documentId)<1)
            throw new DirectorySourceException("资料与目录文件的对应关系已变化，请重新扫描");
    }
    private void validate(Input input) {
        if(input==null || input.name()==null || input.name().isBlank() || input.name().trim().length()>128 || input.rootPath()==null || input.rootPath().isBlank())
            throw new IllegalArgumentException("请填写来源名称和知识库服务可访问的目录");
        if(input.name().chars().anyMatch(Character::isISOControl) || input.rootPath().chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("资料来源包含无效字符");
    }
}
