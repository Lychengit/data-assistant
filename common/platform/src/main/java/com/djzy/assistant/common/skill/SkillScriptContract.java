package com.djzy.assistant.common.skill;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/** 同一附件版本的程序识别信息和作者提供的参数说明。 */
public final class SkillScriptContract {
    private SkillScriptContract() {}

    public record Parameter(String name, String description, boolean required) {}

    /** parameters 为空引用表示未配置，空数组表示作者确认脚本无需参数。 */
    public record Entry(String path, String interpreter, List<Parameter> parameters, String outputDescription) {}

    public static List<Entry> discover(SkillScriptArchive.Contents contents) {
        return contents.files().keySet().stream().sorted().flatMap(path -> SkillScriptArchive.interpreterFor(path).stream()
                .map(interpreter -> new Entry(path, interpreter, null, null))).toList();
    }

    /** 只可修改已识别入口的说明。路径和解释器以附件分析为权威。 */
    public static List<Entry> apply(List<Entry> discovered, List<Entry> changes) {
        if (changes == null || changes.isEmpty()) return discovered;
        if (discovered == null || changes.size() > discovered.size()) throw new IllegalArgumentException("请先保存脚本附件");
        var actual = new HashMap<String, Entry>();
        for (Entry entry : discovered) actual.put(entry.path(), entry);
        var edited = new HashMap<String, Entry>();
        for (Entry change : changes) {
            if (change == null || !actual.containsKey(change.path()) || edited.containsKey(change.path()))
                throw new IllegalArgumentException("脚本说明须对应附件中的有效入口");
            Entry base = actual.get(change.path());
            edited.put(base.path(), new Entry(base.path(), base.interpreter(), validate(change.parameters()), text(change.outputDescription(), 500)));
        }
        return discovered.stream().map(entry -> edited.getOrDefault(entry.path(), entry)).toList();
    }

    private static List<Parameter> validate(List<Parameter> parameters) {
        if (parameters == null) return null;
        if (parameters.size() > 50) throw new IllegalArgumentException("每个脚本最多配置 50 个参数");
        var names = new HashSet<String>();
        boolean optionalSeen = false;
        for (Parameter parameter : parameters) {
            if (parameter == null || parameter.name() == null || parameter.name().isBlank()
                    || !names.add(parameter.name().strip()) || text(parameter.name(), 64).isBlank()
                    || text(parameter.description(), 500) == null || parameter.description().isBlank())
                throw new IllegalArgumentException("参数名称与用途必填，同一入口内名称须唯一");
            if (optionalSeen && parameter.required()) throw new IllegalArgumentException("必填位置参数必须排在可选参数之前");
            optionalSeen |= !parameter.required();
        }
        return parameters.stream().map(p -> new Parameter(p.name().strip(), p.description().strip(), p.required())).toList();
    }

    private static String text(String value, int max) {
        if (value == null) return null;
        String clean = value.strip();
        if (clean.length() > max) throw new IllegalArgumentException("脚本说明超过允许长度");
        return clean;
    }
}
