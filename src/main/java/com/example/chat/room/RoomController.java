package com.example.chat.room;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.example.chat.message.MessageService;
import com.example.chat.message.dto.ChatMessage;
import com.example.chat.room.dto.CreateRoomRequest;
import com.example.chat.room.dto.RoomDto;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/rooms")
public class RoomController {

    private final RoomService roomService;
    private final MessageService messageService;

    public RoomController(RoomService roomService, MessageService messageService) {
        this.roomService = roomService;
        this.messageService = messageService;
    }

    @GetMapping
    public List<RoomDto> listRooms(Authentication authentication) {
        return roomService.listRooms(authentication.getName());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RoomDto createRoom(@Valid @RequestBody CreateRoomRequest request, Authentication authentication) {
        return roomService.createRoom(authentication.getName(), request);
    }

    @PostMapping("/{roomId}/join")
    public RoomDto joinRoom(@PathVariable Long roomId, Authentication authentication) {
        return roomService.joinRoom(authentication.getName(), roomId);
    }

    @GetMapping("/{roomId}/messages")
    public List<ChatMessage> recentMessages(@PathVariable Long roomId,
                                            @RequestParam(defaultValue = "50") int limit,
                                            Authentication authentication) {
        return messageService.getRecentMessages(authentication.getName(), roomId, limit);
    }
}
