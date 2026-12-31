package com.example.chat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class ChatApplicationTests {

    @Test
    void contextLoads() {
        // Verifies the Spring context (JPA, security, WebSocket config) starts up.
    }
}
