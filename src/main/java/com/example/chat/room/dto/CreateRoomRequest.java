package com.example.chat.room.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateRoomRequest(
        @NotBlank(message = "Room name is required")
        @Size(min = 2, max = 50, message = "Room name must be 2-50 characters")
        String name,

        @Size(max = 200, message = "Description must be at most 200 characters")
        String description) {
}
