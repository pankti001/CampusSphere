package com.campussphere.backend.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Every five minutes: study reminders, missed sessions, exam and goal notices and the weekly summary (see
 * {@link StudyNotices#sendReminders()}). Until the phase 2 tables exist (V28) it only logs once and does nothing.
 * Set app.study.reminders-enabled=false to stop it.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "app.study.reminders-enabled", havingValue = "true", matchIfMissing = true)
class StudyReminders {
    private static final Logger log = LoggerFactory.getLogger(StudyReminders.class);
    private final StudyNotices notices;
    private final StudyAssistant assistant;
    private boolean warned, assistantWarned;

    StudyReminders(StudyNotices notices, StudyAssistant assistant) {
        this.notices = notices;
        this.assistant = assistant;
    }

    @Scheduled(initialDelay = 90_000, fixedDelay = 300_000)
    void remind() {
        try {
            int added = notices.sendReminders();
            if (added > 0) log.info("Added {} study planner notice(s)", added);
        } catch (BadSqlGrammarException missingTables) {
            if (!warned) log.info("Study planner reminders are waiting for the study planner tables (V27 and V28)");
            warned = true;
        }
        try {
            int removed = assistant.purge();
            if (removed > 0) log.info("Removed {} study assistant message(s) and action(s) older than 30 days", removed);
        } catch (BadSqlGrammarException missingTables) {
            if (!assistantWarned) log.info("Study assistant clean-up is waiting for the assistant tables (V29)");
            assistantWarned = true;
        }
    }
}
