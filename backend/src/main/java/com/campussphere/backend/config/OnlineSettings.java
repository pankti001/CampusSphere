package com.campussphere.backend.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** The online server refuses to start with a password inside the database address, because addresses end up in logs. */
@Configuration(proxyBeanMethods = false)
@Profile("online")
class OnlineSettings {
    OnlineSettings(@Value("${spring.datasource.url}") String url) { check(url); }

    static void check(String url) {
        if (url.matches("(?i).*([?&](user|password)=|//[^/]*@).*"))
            throw new IllegalStateException("DB_URL must not contain the user name or password; use DB_USERNAME and DB_PASSWORD");
    }
}
