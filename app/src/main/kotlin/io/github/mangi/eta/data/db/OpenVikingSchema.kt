package io.github.mangi.eta.data.db

import androidx.sqlite.db.SupportSQLiteDatabase

/** Kept alongside entities so migration SQL and Room declarations can be audited together. */
internal object OpenVikingSchema {
    fun create(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS openviking_sessions (id TEXT NOT NULL PRIMARY KEY, connection_id TEXT NOT NULL, local_scope_key TEXT NOT NULL, context_epoch INTEGER NOT NULL, remote_session_id TEXT NOT NULL, remote_created INTEGER NOT NULL, next_seq INTEGER NOT NULL, acked_seq INTEGER NOT NULL, archived_seq INTEGER NOT NULL, extracted_seq INTEGER NOT NULL, last_append_at INTEGER NOT NULL, last_commit_at INTEGER NOT NULL)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_openviking_sessions_connection_id_local_scope_key_context_epoch ON openviking_sessions(connection_id,local_scope_key,context_epoch)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_openviking_sessions_remote_session_id ON openviking_sessions(remote_session_id)")
        db.execSQL("CREATE TABLE IF NOT EXISTS openviking_outbox (id TEXT NOT NULL PRIMARY KEY, session_id TEXT NOT NULL, connection_id TEXT NOT NULL, source_message_key TEXT NOT NULL, capture_version INTEGER NOT NULL, seq INTEGER NOT NULL, turn_id TEXT NOT NULL, payload_cipher BLOB NOT NULL, token_estimate INTEGER NOT NULL, byte_count INTEGER NOT NULL, priority INTEGER NOT NULL, state TEXT NOT NULL, operation_id TEXT, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL, FOREIGN KEY(session_id) REFERENCES openviking_sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_openviking_outbox_session_id_source_message_key_capture_version ON openviking_outbox(session_id,source_message_key,capture_version)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_openviking_outbox_session_id_seq ON openviking_outbox(session_id,seq)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_openviking_outbox_connection_id_state_created_at ON openviking_outbox(connection_id,state,created_at)")
        db.execSQL("CREATE TABLE IF NOT EXISTS openviking_operations (id TEXT NOT NULL PRIMARY KEY, connection_id TEXT NOT NULL, session_id TEXT NOT NULL, kind TEXT NOT NULL, state TEXT NOT NULL, request_cipher BLOB NOT NULL, through_seq INTEGER NOT NULL, attempt_count INTEGER NOT NULL, next_attempt_at INTEGER NOT NULL, task_id TEXT, error_code TEXT, created_at INTEGER NOT NULL, FOREIGN KEY(session_id) REFERENCES openviking_sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_openviking_operations_session_id ON openviking_operations(session_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_openviking_operations_connection_id_state ON openviking_operations(connection_id,state)")
        db.execSQL("CREATE TABLE IF NOT EXISTS openviking_injections (connection_id TEXT NOT NULL, local_scope_key TEXT NOT NULL, message_id TEXT NOT NULL, context_epoch INTEGER NOT NULL, outcome TEXT NOT NULL, payload_cipher BLOB, payload_version INTEGER NOT NULL, token_count INTEGER NOT NULL, created_at INTEGER NOT NULL, PRIMARY KEY(connection_id,local_scope_key,message_id,context_epoch))")
        db.execSQL("CREATE TABLE IF NOT EXISTS openviking_cache (connection_id TEXT NOT NULL, cache_kind TEXT NOT NULL, cache_key TEXT NOT NULL, payload_cipher BLOB NOT NULL, expires_at INTEGER NOT NULL, PRIMARY KEY(connection_id,cache_kind,cache_key))")
        db.execSQL("CREATE TABLE IF NOT EXISTS openviking_sync_state (connection_id TEXT NOT NULL PRIMARY KEY, lease_owner TEXT, lease_until INTEGER NOT NULL, paused_reason TEXT, last_error TEXT, last_success_at INTEGER NOT NULL, evicted_count INTEGER NOT NULL)")
    }
}
