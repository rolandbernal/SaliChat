package com.example.chat.room;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface RoomRepository extends JpaRepository<Room, Long> {

    List<Room> findAllByOrderByCreatedAtDesc();

    boolean existsByNameIgnoreCase(String name);
}
