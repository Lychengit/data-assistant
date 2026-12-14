package com.djzy.assistant.runtime.agentscope;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.CompositeFilesystem;
import io.agentscope.harness.agent.filesystem.OverlayFilesystem;
import io.agentscope.harness.agent.filesystem.RoutedSandboxFilesystem;
import io.agentscope.harness.agent.filesystem.remote.RemoteFilesystem;

/** 将模型的文件读取限制在转存结果的数据库存储层，按行读取由框架处理。 */
public final class SharedResultReader {
    static final String DIRECTORY = "large_tool_results";
    static final String PREFIX = DIRECTORY + "/";
    private static final int DEFAULT_CHARACTER_LIMIT = 4000;
    private static final int MAX_CHARACTER_LIMIT = 8000;

    private final RemoteFilesystem storage;

    public SharedResultReader(AbstractFilesystem workspace) {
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
    }

    @Tool(name = "read_file", description = "读取当前用户的转存结果。出现 next_char_offset 数字时，保持 path、offset 和 limit 不变，将数字作为 char_offset 续读，直到 next_char_offset=null。", readOnly = true)
    public String readFile(
            RuntimeContext context,
            @ToolParam(name = "path", description = "工具结果提供的 large_tool_results/ 相对路径") String path,
            @ToolParam(name = "offset", description = "起始行，从 0 开始", required = false) Integer offset,
            @ToolParam(name = "limit", description = "要读取的行数，省略或为 0 时选到文末", required = false) Integer limit,
            @ToolParam(name = "char_offset", description = "所选行范围内的 Unicode 字符位置，从 0 开始，含换行符", required = false) Integer charOffset,
            @ToolParam(name = "char_limit", description = "每段字数，默认 4000，最多 8000", required = false) Integer charLimit) {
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
        int line = offset == null ? 0 : offset;
        int lines = limit == null ? 0 : limit;
        int start = charOffset == null ? 0 : charOffset;
        int size = charLimit == null ? DEFAULT_CHARACTER_LIMIT : charLimit;
        if (line < 0 || lines < 0 || lines > Integer.MAX_VALUE - line || start < 0
                || size < 1 || size > MAX_CHARACTER_LIMIT) {
            return "Error: 请提供有效的非负 offset、limit 和 char_offset，char_limit 为 1 至 8000";
        }
        // 首次读取和续读都交给同一远程存储选择行。字符位置始终从所选范围起点计算，
        // 避免首次按多行读取、下一页却缩小到单行而遗漏后续内容。
        var result = storage.read(context, storedPath, line, lines);
        if (!result.isSuccess()) return "Error: " + result.error();
        String content = result.fileData().content();
        int count = content.codePointCount(0, content.length());
        if (start > count) return "Error: char_offset 超过所选行范围的长度";
        if (charOffset == null && charLimit == null && count <= size) return content;

        // 对外保持 next_char_offset 协议，位置以 Unicode 码点计，不拆开辅助平面字符。
        int end = start + Math.min(size, count - start);
        int from = content.offsetByCodePoints(0, start);
        int to = content.offsetByCodePoints(from, end - start);
        String next = end < count ? Integer.toString(end) : "null";
        return "line_offset=" + line + " line_limit=" + lines + " next_char_offset=" + next + "\n"
                + content.substring(from, to);
    }
}
