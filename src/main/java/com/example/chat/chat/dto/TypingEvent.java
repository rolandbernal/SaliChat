package com.example.chat.chat.dto;

public record TypingEvent(String username, String displayName, boolean typing) {
}
