package com.campussphere.backend.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OnlineSettingsTest {
    @Test void aPasswordInTheDatabaseAddressIsRefused() {
        assertDoesNotThrow(() -> OnlineSettings.check("jdbc:postgresql://db.example.test/neondb?sslmode=verify-full"));
        for (String url : new String[]{"jdbc:postgresql://db.example.test/neondb?user=a&password=b",
                "jdbc:postgresql://db.example.test/neondb?sslmode=require&PASSWORD=b", "jdbc:postgresql://a:b@db.example.test/neondb"}) {
            var refused = assertThrows(IllegalStateException.class, () -> OnlineSettings.check(url));
            assertFalse(refused.getMessage().contains("example.test"));
        }
    }
}
