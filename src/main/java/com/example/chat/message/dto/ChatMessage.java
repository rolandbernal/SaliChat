package com.example.chat.message.dto;

import java.time.Instant;

import com.example.chat.message.Message;

public record ChatMessage(
        Long id,
        Long roomId,
        Long senderId,
        String senderUsername,
        String senderDisplayName,
        String content,
        Instant sentAt) {

    public static ChatMessage from(Message message) {
        return new ChatMessage(
                message.getId(),
                message.getRoom().getId(),
                message.getSender().getId(),
                message.getSender().getUsername(),
                message.getSender().getDisplayName(),
                message.getContent(),
                message.getSentAt());
    }
}
