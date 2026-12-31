package com.example.chat.message;

import java.util.ArrayList;
import java.util.List;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chat.common.ApiException;
import com.example.chat.message.dto.ChatMessage;
import com.example.chat.room.Room;
import com.example.chat.room.RoomService;
import com.example.chat.user.User;

@Service
public class MessageService {

    public static final int MAX_CONTENT_LENGTH = 2000;

    private final MessageRepository messageRepository;
    private final RoomService roomService;
    private final SimpMessagingTemplate messagingTemplate;

    public MessageService(MessageRepository messageRepository,
                          RoomService roomService,
                          SimpMessagingTemplate messagingTemplate) {
        this.messageRepository = messageRepository;
        this.roomService = roomService;
        this.messagingTemplate = messagingTemplate;
    }

    /**
     * Validates membership, persists the message and broadcasts it to the room topic.
     */
    @Transactional
    public ChatMessage sendMessage(String username, Long roomId, String content) {
        User sender = roomService.requireMember(username, roomId);
        String text = content == null ? "" : content.trim();
        if (text.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Message cannot be empty");
        }
        if (text.length() > MAX_CONTENT_LENGTH) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Message is too long (max " + MAX_CONTENT_LENGTH + " characters)");
        }
        Room room = roomService.getRoom(roomId);
        Message saved = messageRepository.save(new Message(room, sender, text));
        ChatMessage dto = ChatMessage.from(saved);
        messagingTemplate.convertAndSend("/topic/rooms/" + roomId, dto);
        return dto;
    }

    /**
     * Returns up to {@code limit} most recent messages, oldest first.
     */
    @Transactional(readOnly = true)
    public List<ChatMessage> getRecentMessages(String username, Long roomId, int limit) {
        roomService.requireMember(username, roomId);
        int size = Math.max(1, Math.min(limit, 200));
        List<Message> latestFirst = messageRepository.findByRoomIdOrderBySentAtDescIdDesc(roomId, PageRequest.of(0, size));
        List<ChatMessage> oldestFirst = new ArrayList<>(latestFirst.size());
        for (int i = latestFirst.size() - 1; i >= 0; i--) {
            oldestFirst.add(ChatMessage.from(latestFirst.get(i)));
        }
        return oldestFirst;
    }
}
