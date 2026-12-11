package com.stocktrading.simulator.assistant.model;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Structured response returned by {@code TradingAgentService} after processing a user message.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AgentResponse {

    private String conversationId;
    private String message;
    private List<String> toolsUsed = new ArrayList<>();
    private List<StructuredToolData> structuredData;
    private Boolean structuredDataTruncated;
    private boolean success;
    private String error;
    private Instant timestamp;

    public AgentResponse() {}

    public AgentResponse(String conversationId,
                         String message,
                         List<String> toolsUsed,
                         boolean success,
                         String error,
                         Instant timestamp) {
        this(conversationId, message, toolsUsed, null, success, error, timestamp);
    }

    public AgentResponse(String conversationId,
                         String message,
                         List<String> toolsUsed,
                         List<StructuredToolData> structuredData,
                         boolean success,
                         String error,
                         Instant timestamp) {
        this(conversationId, message, toolsUsed, structuredData, null, success, error, timestamp);
    }

    public AgentResponse(String conversationId,
                         String message,
                         List<String> toolsUsed,
                         List<StructuredToolData> structuredData,
                         Boolean structuredDataTruncated,
                         boolean success,
                         String error,
                         Instant timestamp) {
        this.conversationId = conversationId;
        this.message = message;
        this.toolsUsed = toolsUsed != null ? new ArrayList<>(toolsUsed) : new ArrayList<>();
        this.structuredData = (structuredData != null && !structuredData.isEmpty())
                ? new ArrayList<>(structuredData)
                : null;
        this.structuredDataTruncated = Boolean.TRUE.equals(structuredDataTruncated) ? Boolean.TRUE : null;
        this.success = success;
        this.error = error;
        this.timestamp = timestamp != null ? timestamp : Instant.now();
    }

    public static AgentResponse success(String conversationId, String message, List<String> toolsUsed) {
        return new AgentResponse(conversationId, message, toolsUsed, null, null, true, null, Instant.now());
    }

    public static AgentResponse success(String conversationId,
                                        String message,
                                        List<String> toolsUsed,
                                        List<StructuredToolData> structuredData) {
        return new AgentResponse(conversationId, message, toolsUsed, structuredData, null, true, null, Instant.now());
    }

    public static AgentResponse success(String conversationId,
                                        String message,
                                        List<String> toolsUsed,
                                        List<StructuredToolData> structuredData,
                                        boolean structuredDataTruncated) {
        return new AgentResponse(
                conversationId,
                message,
                toolsUsed,
                structuredData,
                structuredDataTruncated ? Boolean.TRUE : null,
                true,
                null,
                Instant.now()
        );
    }

    public static AgentResponse error(String conversationId, String errorMessage, String errorCode) {
        return new AgentResponse(conversationId, errorMessage, Collections.emptyList(), false, errorCode, Instant.now());
    }

    public String getConversationId() {
        return conversationId;
    }

    public void setConversationId(String conversationId) {
        this.conversationId = conversationId;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public List<String> getToolsUsed() {
        return Collections.unmodifiableList(toolsUsed);
    }

    public void setToolsUsed(List<String> toolsUsed) {
        this.toolsUsed = toolsUsed != null ? new ArrayList<>(toolsUsed) : new ArrayList<>();
    }

    public List<StructuredToolData> getStructuredData() {
        return structuredData != null ? Collections.unmodifiableList(structuredData) : null;
    }

    public void setStructuredData(List<StructuredToolData> structuredData) {
        this.structuredData = (structuredData != null && !structuredData.isEmpty())
                ? new ArrayList<>(structuredData)
                : null;
    }

    public Boolean getStructuredDataTruncated() {
        return structuredDataTruncated;
    }

    public void setStructuredDataTruncated(Boolean structuredDataTruncated) {
        this.structuredDataTruncated = Boolean.TRUE.equals(structuredDataTruncated) ? Boolean.TRUE : null;
    }

    public boolean isSuccess() {
        return success;
    }

    public void setSuccess(boolean success) {
        this.success = success;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }

    public Instant getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(Instant timestamp) {
        this.timestamp = timestamp;
    }
}
