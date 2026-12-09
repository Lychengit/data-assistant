package com.djzy.assistant.management.service;

public class KnowledgeBusyException extends RuntimeException {
    public KnowledgeBusyException() { super("资料正在处理或结果待确认，请稍后再试"); }
    public KnowledgeBusyException(String message) { super(message); }
}
