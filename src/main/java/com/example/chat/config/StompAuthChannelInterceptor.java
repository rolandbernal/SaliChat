package com.example.chat.config;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import com.example.chat.auth.JwtService;
import com.example.chat.room.RoomMemberRepository;
import com.example.chat.user.User;
import com.example.chat.user.UserRepository;

import io.jsonwebtoken.JwtException;

/**
 * Authenticates STOMP CONNECT frames using the JWT from the "Authorization" native header,
 * and makes sure clients can only subscribe to rooms they are a member of.
 */
@Component
public class StompAuthChannelInterceptor implements ChannelInterceptor {

    private static final Pattern ROOM_TOPIC = Pattern.compile("^/topic/rooms/(\\d+)(/typing)?$");
    private static final String USER_ERRORS_DESTINATION = "/user/queue/errors";
    private static final String SESSION_USERNAME_ATTR = "chat.username";

    private final JwtService jwtService;
    private final UserRepository userRepository;
    private final RoomMemberRepository roomMemberRepository;

    public StompAuthChannelInterceptor(JwtService jwtService,
                                       UserRepository userRepository,
                                       RoomMemberRepository roomMemberRepository) {
        this.jwtService = jwtService;
        this.userRepository = userRepository;
        this.roomMemberRepository = roomMemberRepository;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }

        StompCommand command = accessor.getCommand();
        if (command == StompCommand.CONNECT) {
            authenticate(accessor);
        } else if (command == StompCommand.SEND || command == StompCommand.SUBSCRIBE) {
            String username = resolveUsername(accessor);
            if (username == null) {
                throw new MessagingException("Not authenticated");
            }
            if (command == StompCommand.SUBSCRIBE) {
                authorizeSubscription(accessor, username);
            }
        }
        return message;
    }

    private void authenticate(StompHeaderAccessor accessor) {
        String header = accessor.getFirstNativeHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            throw new MessagingException("Missing or invalid Authorization header");
        }
        String username;
        try {
            username = jwtService.extractUsername(header.substring(7).trim());
        } catch (JwtException | IllegalArgumentException ex) {
            throw new MessagingException("Invalid or expired token");
        }
        if (username == null || !userRepository.existsByUsername(username)) {
            throw new MessagingException("User not found");
        }
        accessor.setUser(authenticationFor(username));
        Map<String, Object> sessionAttributes = accessor.getSessionAttributes();
        if (sessionAttributes != null) {
            sessionAttributes.put(SESSION_USERNAME_ATTR, username);
        }
    }

    /**
     * Returns the authenticated username for SEND/SUBSCRIBE frames. Falls back to the username
     * stored in the WebSocket session on CONNECT, so it works whether or not the broker
     * propagated the Principal on its own.
     */
    private String resolveUsername(StompHeaderAccessor accessor) {
        Principal user = accessor.getUser();
        if (user instanceof UsernamePasswordAuthenticationToken) {
            return user.getName();
        }
        Map<String, Object> sessionAttributes = accessor.getSessionAttributes();
        Object stored = sessionAttributes == null ? null : sessionAttributes.get(SESSION_USERNAME_ATTR);
        if (stored instanceof String username) {
            accessor.setUser(authenticationFor(username));
            return username;
        }
        return null;
    }

    private void authorizeSubscription(StompHeaderAccessor accessor, String username) {
        String destination = accessor.getDestination();
        if (destination == null) {
            throw new MessagingException("Missing destination");
        }
        if (USER_ERRORS_DESTINATION.equals(destination)) {
            return;
        }
        Matcher matcher = ROOM_TOPIC.matcher(destination);
        if (!matcher.matches()) {
            throw new MessagingException("Subscription to '" + destination + "' is not allowed");
        }
        Long roomId = Long.valueOf(matcher.group(1));
        User entity = userRepository.findByUsername(username)
                .orElseThrow(() -> new MessagingException("User not found"));
        if (!roomMemberRepository.existsByRoomIdAndUserId(roomId, entity.getId())) {
            throw new MessagingException("You must join the room before subscribing to it");
        }
    }

    private UsernamePasswordAuthenticationToken authenticationFor(String username) {
        return new UsernamePasswordAuthenticationToken(
                username, null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
    }
}
