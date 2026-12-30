package com.campussphere.backend.service;

import java.util.Optional;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Keeps uploaded files in the database (table stored_files) instead of a folder. The online server uses this because a
 * free host loses its own files at every restart. The checks on uploads are the same as for the folder.
 */
@Component
@ConditionalOnProperty(name = "app.files.storage", havingValue = "database")
class DatabaseFiles extends MaterialFiles {
    private final JdbcTemplate db;
    private final TransactionTemplate own;

    DatabaseFiles(JdbcTemplate db, PlatformTransactionManager transactions) {
        super(System.getProperty("java.io.tmpdir"));
        this.db = db;
        this.own = new TransactionTemplate(transactions);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Part of the caller's transaction: when that is undone, the file is gone too. */
    @Override void save(UUID key, byte[] bytes) {
        db.update("INSERT INTO public.stored_files (file_key, content) VALUES (?, ?)", key, bytes);
    }

    @Override Optional<Resource> open(UUID key) {
        return db.query("SELECT content FROM public.stored_files WHERE file_key = ?",
                (r, i) -> (Resource) new ByteArrayResource(r.getBytes(1)), key).stream().findFirst();
    }

    /** Files are deleted after the caller's transaction has ended, so this needs a transaction of its own. */
    @Override void delete(UUID key) {
        own.executeWithoutResult(status -> db.update("DELETE FROM public.stored_files WHERE file_key = ?", key));
    }
}
