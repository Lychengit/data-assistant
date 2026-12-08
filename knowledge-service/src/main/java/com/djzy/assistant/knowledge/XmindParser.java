package com.djzy.assistant.knowledge;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipInputStream;

/** 只解析新版 XMind 的 content.json；其他附件保留在原文件中。 */
final class XmindParser {
    private static final ObjectMapper JSON = new ObjectMapper();
    private record Node(JsonNode source, List<String> path, String parentId, String relation) {}

    void parse(InputStream source, OutputStream target) throws IOException {
        try (var zip = new ZipInputStream(source)) {
            java.util.zip.ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!entry.isDirectory() && "content.json".equals(entry.getName())) {
                    writeSheets(zip, target);
                    return;
                }
                zip.closeEntry();
            }
        }
        throw new IOException("未找到 XMind content.json，当前仅支持新版 XMind");
    }

    private void writeSheets(InputStream source, OutputStream target) throws IOException {
        try (JsonParser in = JSON.getFactory().createParser(source);
             JsonGenerator out = JSON.getFactory().createGenerator(target)) {
            if (in.nextToken() != JsonToken.START_ARRAY) throw new IOException("XMind 结构不是画布数组");
            out.writeStartObject(); out.writeStringField("format", "xmind-structure-v1"); out.writeArrayFieldStart("sheets");
            int count = 0;
            while (in.nextToken() != JsonToken.END_ARRAY) {
                if (in.currentToken() != JsonToken.START_OBJECT) throw new IOException("XMind 画布结构无效");
                JsonNode sheet = JSON.readTree(in);
                if (!sheet.isObject() || !sheet.path("rootTopic").isObject()) throw new IOException("XMind 画布缺少根节点");
                out.writeStartObject(); out.writeObjectFieldStart("source");
                var sheetFields = sheet.fields();
                while (sheetFields.hasNext()) {
                    Map.Entry<String,JsonNode> field = sheetFields.next();
                    if (!"rootTopic".equals(field.getKey())) { out.writeFieldName(field.getKey()); JSON.writeTree(out, field.getValue()); }
                }
                out.writeEndObject(); out.writeArrayFieldStart("nodes");
                var stack = new ArrayDeque<Node>();
                stack.push(new Node(sheet.path("rootTopic"), List.of(), null, "root"));
                while (!stack.isEmpty()) {
                    Node node=stack.pop(); JsonNode topic=node.source();
                    String title=topic.path("title").asText("");
                    List<String> path=new ArrayList<>(node.path()); path.add(title);
                    String id=topic.path("id").isTextual() ? topic.path("id").asText() : null;
                    out.writeStartObject(); out.writeArrayFieldStart("path"); for (String part:path) out.writeString(part); out.writeEndArray();
                    if (node.parentId()!=null) out.writeStringField("parentId",node.parentId()); else out.writeNullField("parentId");
                    out.writeStringField("relation",node.relation()); out.writeObjectFieldStart("source");
                    var fields=topic.fields();
                    while (fields.hasNext()) {
                        var field=fields.next();
                        if (!"children".equals(field.getKey())) { out.writeFieldName(field.getKey()); JSON.writeTree(out,field.getValue()); }
                    }
                    out.writeEndObject(); out.writeEndObject();
                    JsonNode groups=topic.path("children");
                    if (groups.isObject()) {
                        List<Node> next=new ArrayList<>();
                        groups.fields().forEachRemaining(group -> {
                            if (group.getValue().isArray()) for (JsonNode child:group.getValue()) {
                                if (child.isObject()) next.add(new Node(child,path,id,group.getKey()));
                            }
                        });
                        for (int i=next.size()-1;i>=0;i--) stack.push(next.get(i));
                    }
                }
                out.writeEndArray(); out.writeEndObject(); count++;
            }
            if (count==0) throw new IOException("XMind 不包含画布");
            if (in.nextToken()!=null) throw new IOException("XMind 数据包含额外内容");
            out.writeEndArray(); out.writeEndObject();
        }
    }
}
