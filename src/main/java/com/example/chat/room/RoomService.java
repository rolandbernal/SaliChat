package com.example.chat.room;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chat.common.ApiException;
import com.example.chat.room.dto.CreateRoomRequest;
import com.example.chat.room.dto.RoomDto;
import com.example.chat.user.User;
import com.example.chat.user.UserRepository;

@Service
public class RoomService {

    private final RoomRepository roomRepository;
    private final RoomMemberRepository roomMemberRepository;
    private final UserRepository userRepository;

    public RoomService(RoomRepository roomRepository,
                       RoomMemberRepository roomMemberRepository,
                       UserRepository userRepository) {
        this.roomRepository = roomRepository;
        this.roomMemberRepository = roomMemberRepository;
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public List<RoomDto> listRooms(String username) {
        User user = getUser(username);
        return roomRepository.findAllByOrderByCreatedAtDesc().stream()
                .map(room -> toDto(room, user.getId()))
                .toList();
    }

    @Transactional
    public RoomDto createRoom(String username, CreateRoomRequest request) {
        User user = getUser(username);
        String name = request.name().trim();
        if (roomRepository.existsByNameIgnoreCase(name)) {
            throw new ApiException(HttpStatus.CONFLICT, "A room with that name already exists");
        }
        String description = request.description() == null ? "" : request.description().trim();
        Room room = roomRepository.save(new Room(name, description, user));
        roomMemberRepository.save(new RoomMember(room, user));
        return toDto(room, user.getId());
    }

    @Transactional
    public RoomDto joinRoom(String username, Long roomId) {
        User user = getUser(username);
        Room room = getRoom(roomId);
        if (!roomMemberRepository.existsByRoomIdAndUserId(roomId, user.getId())) {
            roomMemberRepository.save(new RoomMember(room, user));
        }
        return toDto(room, user.getId());
    }

    /**
     * Returns the user only if they are a member of the given room.
     */
    @Transactional(readOnly = true)
    public User requireMember(String username, Long roomId) {
        User user = getUser(username);
        if (!roomRepository.existsById(roomId)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Room not found");
        }
        if (!roomMemberRepository.existsByRoomIdAndUserId(roomId, user.getId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You must join the room first");
        }
        return user;
    }

    @Transactional(readOnly = true)
    public Room getRoom(Long roomId) {
        return roomRepository.findById(roomId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Room not found"));
    }

    private User getUser(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "User not found"));
    }

    private RoomDto toDto(Room room, Long userId) {
        long memberCount = roomMemberRepository.countByRoomId(room.getId());
        boolean joined = roomMemberRepository.existsByRoomIdAndUserId(room.getId(), userId);
        return new RoomDto(
                room.getId(),
                room.getName(),
                room.getDescription(),
                room.getCreatedBy().getUsername(),
                memberCount,
                joined,
                room.getCreatedAt());
    }
}
