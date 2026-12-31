package com.example.chat.room.dto;

import java.time.Instant;

public record RoomDto(
        Long id,
        String name,
        String description,
        String createdBy,
        long memberCount,
        boolean joined,
        Instant createdAt) {
}
