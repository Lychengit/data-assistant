package com.djzy.assistant.knowledge;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface KnowledgeSearchMapper {
    /** 列出当前账号可访问的已启用知识库，供 Agent 选择库和检索方式。 */
    List<LibraryRow> listLibraries(@Param("user") String user);

    /** 在省略检索能力时，从同一授权范围读取该库的配置。 */
    LibraryRow visibleLibrary(@Param("user") String user, @Param("library") String library);

    /** 检索前和远程检索结束后各查一次，避免检索期间撤权后仍交付结果。 */
    boolean allowed(@Param("user") String user, @Param("library") String library, @Param("capability") String capability);

    /** 只查当前有效、且该检索能力索引已就绪的文档。 */
    String currentSourceName(@Param("id") UUID id, @Param("library") String library, @Param("capability") String capability);

    record LibraryRow(String code, String name, String description, boolean relationEnabled, boolean documentEnabled) {}
}
