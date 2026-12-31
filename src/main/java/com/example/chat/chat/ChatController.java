package com.example.chat.chat;

import java.security.Principal;
import java.util.Map;

import org.springframework.messaging.MessagingException;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.annotation.SendToUser;
import org.springframework.stereotype.Controller;

import com.example.chat.chat.dto.SendMessageRequest;
import com.example.chat.chat.dto.TypingEvent;
import com.example.chat.chat.dto.TypingRequest;
import com.example.chat.common.ApiException;
import com.example.chat.message.MessageService;
import com.example.chat.room.RoomService;
import com.example.chat.user.User;

@Controller
public class ChatController {

    private final MessageService messageService;
    private final RoomService roomService;
    private final SimpMessagingTemplate messagingTemplate;

    public ChatController(MessageService messageService,
                          RoomService roomService,
                          SimpMessagingTemplate messagingTemplate) {
        this.messageService = messageService;
        this.roomService = roomService;
        this.messagingTemplate = messagingTemplate;
    }

    /**
     * Client sends to /app/rooms/{roomId}/send; the persisted message is broadcast to /topic/rooms/{roomId}.
     */
    @MessageMapping("/rooms/{roomId}/send")
    public void sendMessage(@DestinationVariable Long roomId,
                            @Payload SendMessageRequest request,
                            Principal principal) {
        requirePrincipal(principal);
        messageService.sendMessage(principal.getName(), roomId, request.content());
    }

    /**
     * Client sends to /app/rooms/{roomId}/typing; the event is broadcast to /topic/rooms/{roomId}/typing.
     */
    @MessageMapping("/rooms/{roomId}/typing")
    public void typing(@DestinationVariable Long roomId,
                       @Payload TypingRequest request,
                       Principal principal) {
        requirePrincipal(principal);
        User user = roomService.requireMember(principal.getName(), roomId);
        messagingTemplate.convertAndSend("/topic/rooms/" + roomId + "/typing",
                new TypingEvent(user.getUsername(), user.getDisplayName(), request.typing()));
    }

    /**
     * Sends errors from message handlers only to the user who triggered them.
     */
    @MessageExceptionHandler
    @SendToUser("/queue/errors")
    public Map<String, String> handleException(Exception ex) {
        String message = (ex instanceof MessagingException || ex instanceof ApiException || ex instanceof IllegalArgumentException)
                ? ex.getMessage()
                : "Could not process the message";
        return Map.of("error", message == null || message.isBlank() ? "Something went wrong" : message);
    }

    private void requirePrincipal(Principal principal) {
        if (principal == null) {
            throw new MessagingException("Not authenticated");
        }
    }
}
