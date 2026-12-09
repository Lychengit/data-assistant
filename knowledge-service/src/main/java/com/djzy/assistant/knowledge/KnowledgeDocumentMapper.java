package com.djzy.assistant.knowledge;

import com.djzy.assistant.common.knowledge.KnowledgeUpload;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface KnowledgeDocumentMapper {
    boolean libraryExists(@Param("library") String library);
    List<KnowledgeDocuments.Document> list(@Param("library") String library);
    List<Map<String,Object>> activeTasks(@Param("library") String library);
    KnowledgeDocuments.Document find(@Param("library") String library, @Param("id") UUID id);
    KnowledgeDocuments.Document registeredUpload(@Param("upload") KnowledgeUpload upload);
    KnowledgeDocuments.Document registeredDirectory(@Param("source") KnowledgeDocuments.DirectoryImport source);
    int insert(@Param("upload") KnowledgeUpload upload, @Param("key") String key);
    String lockActive(@Param("library") String library, @Param("id") UUID id);
    boolean hasStaged(@Param("group") UUID group);
    int stage(@Param("id") UUID id, @Param("group") UUID group);
    boolean directoryReplacementMatches(@Param("library") String library, @Param("sourceId") UUID sourceId,
            @Param("revision") long revision, @Param("relative") String relative, @Param("id") UUID id);
    int attachDirectory(@Param("library") String library, @Param("id") UUID id, @Param("sourceId") UUID sourceId,
            @Param("revision") long revision, @Param("relative") String relative, @Param("modified") long modified);
    String lockDocument(@Param("library") String library, @Param("id") UUID id);
    int retryParse(@Param("library") String library, @Param("id") UUID id);
    int retryIndex(@Param("library") String library, @Param("id") UUID id, @Param("relation") boolean relation);
}
