package com.example.chat.auth.dto;

import com.example.chat.user.UserDto;

public record AuthResponse(String token, UserDto user) {
}
