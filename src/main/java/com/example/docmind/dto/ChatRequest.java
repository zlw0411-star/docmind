package com.example.docmind.dto;

public record ChatRequest(
        String conversationId,
        String message,
        String mode,
        String resumeId
) {
}
