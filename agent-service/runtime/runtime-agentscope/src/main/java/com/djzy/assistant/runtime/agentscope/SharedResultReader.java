package com.djzy.assistant.runtime.agentscope;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.CompositeFilesystem;
import io.agentscope.harness.agent.filesystem.OverlayFilesystem;
import io.agentscope.harness.agent.filesystem.RoutedSandboxFilesystem;
import io.agentscope.harness.agent.filesystem.remote.RemoteFilesystem;
import io.agentscope.harness.agent.tool.FilesystemTool;

/** 将模型的文件读取限制在转存结果的数据库存储层，按行读取由框架处理。 */
public final class SharedResultReader {
    static final String DIRECTORY = "large_tool_results";
    static final String PREFIX = DIRECTORY + "/";
    private static final int DEFAULT_CHARACTER_LIMIT = 4000;
    private static final int MAX_CHARACTER_LIMIT = 8000;

    private final FilesystemTool reader;
    private final RemoteFilesystem storage;

    SharedResultReader(AbstractFilesystem workspace) {
        // 用实际转存路由取得数据库存储层，沿用它的用户命名空间和既有文件键。
        AbstractFilesystem route = switch (workspace) {
            case CompositeFilesystem composite -> composite.filesystemFor(PREFIX);
            case RoutedSandboxFilesystem sandbox -> sandbox.backendFor(PREFIX);
            default -> throw new IllegalStateException("转存结果缺少共享路由");
        };
        if (!(route instanceof OverlayFilesystem overlay) || !(overlay.upper() instanceof RemoteFilesystem remote)) {
            throw new IllegalStateException("转存结果缺少数据库存储层");
        }
        storage = remote;
        reader = new FilesystemTool(storage);
    }

    @Tool(name = "read_file", description = "读取当前用户的转存结果。普通结果按行读取。单行过长时设置 char_offset 和 char_limit 分段查看。", readOnly = true)
    public String readFile(
            RuntimeContext context,
            @ToolParam(name = "path", description = "工具结果提供的 large_tool_results/ 相对路径") String path,
            @ToolParam(name = "offset", description = "起始行，从 0 开始", required = false) Integer offset,
            @ToolParam(name = "limit", description = "本次读取的行数", required = false) Integer limit,
            @ToolParam(name = "char_offset", description = "单行字符起点，从 0 开始，续读用 next_char_offset", required = false) Integer charOffset,
            @ToolParam(name = "char_limit", description = "单行分段字数，默认 4000，最多 8000", required = false) Integer charLimit) {
        if (context == null || context.getUserId() == null || context.getUserId().isBlank()) {
            return "Error: 缺少读取转存结果所需的用户身份";
        }
        if (path == null || !path.startsWith(PREFIX)) {
            return "Error: 只能读取转存结果目录中的文件";
        }
        String key = path.substring(PREFIX.length());
        for (String part : key.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..") || part.contains("\\")
                    || part.contains(":") || part.chars().anyMatch(Character::isISOControl)) {
                return "Error: 转存结果路径无效";
            }
        }
        // CompositeFilesystem 写入时将路由前缀换成一个前导斜杠。
        String storedPath = "/" + key;
        if (charOffset == null && charLimit == null) return reader.readFile(context, storedPath, offset, limit);
        int line = offset == null ? 0 : offset;
        int start = charOffset == null ? 0 : charOffset;
        int size = charLimit == null ? DEFAULT_CHARACTER_LIMIT : charLimit;
        if (line < 0 || start < 0 || size < 1 || size > MAX_CHARACTER_LIMIT || (limit != null && limit != 1)) {
            return "Error: 单行分段时请提供非负的 offset 和 char_offset，limit 省略或为 1，char_limit 为 1 至 8000";
        }
        // 沿用原用户命名空间读取一行，再按 Unicode 字符边界取片段。
        var result = storage.read(context, storedPath, line, 1);
        if (!result.isSuccess()) return "Error: " + result.error();
        String content = result.fileData().content();
        int count = content.codePointCount(0, content.length());
        if (start > count) return "Error: char_offset 超过当前行长度";
        int end = start + Math.min(size, count - start);
        String next = end < count ? Integer.toString(end) : "null";
        return "line_offset=" + line + " next_char_offset=" + next + "\n"
                + content.substring(content.offsetByCodePoints(0, start), content.offsetByCodePoints(0, end));
    }
}
