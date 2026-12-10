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

    private final FilesystemTool reader;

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
        reader = new FilesystemTool(remote);
    }

    @Tool(name = "read_file", description = "按行读取当前用户的转存结果，使用工具结果提供的路径。", readOnly = true)
    public String readFile(
            RuntimeContext context,
            @ToolParam(name = "path", description = "工具结果提供的 large_tool_results/ 相对路径") String path,
            @ToolParam(name = "offset", description = "起始行，从 0 开始", required = false) Integer offset,
            @ToolParam(name = "limit", description = "本次读取的行数", required = false) Integer limit) {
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
        return reader.readFile(context, "/" + key, offset, limit);
    }
}
