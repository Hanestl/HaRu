-- Drift SQLite fixed_sql from 89b69b0; each section lists the inclusive schema versions.
-- 1..14
CREATE TABLE IF NOT EXISTS "user_accounts" ("user_id" TEXT NOT NULL, "display_name" TEXT NULL, "avatar_url" TEXT NULL, "created_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), "last_authenticated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("user_id"));
-- 1..1
CREATE TABLE IF NOT EXISTS "playback_positions" ("user_id" TEXT NOT NULL REFERENCES user_accounts (user_id) ON DELETE CASCADE, "video_id" TEXT NOT NULL, "position_ms" INTEGER NOT NULL DEFAULT 0, "duration_ms" INTEGER NULL, "updated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("user_id", "video_id"));
-- 1..4
CREATE TABLE IF NOT EXISTS "download_records" ("id" TEXT NOT NULL, "user_id" TEXT NOT NULL REFERENCES user_accounts (user_id) ON DELETE CASCADE, "video_id" TEXT NOT NULL, "title" TEXT NOT NULL, "quality" TEXT NOT NULL, "state" TEXT NOT NULL, "task_id" TEXT NULL, "file_path" TEXT NULL, "bytes_downloaded" INTEGER NOT NULL DEFAULT 0, "total_bytes" INTEGER NULL, "error_message" TEXT NULL, "created_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), "updated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), "completed_at" INTEGER NULL, PRIMARY KEY ("id"), UNIQUE ("user_id", "video_id", "quality"));
-- 2..7
CREATE TABLE IF NOT EXISTS "playback_positions" ("user_id" TEXT NOT NULL REFERENCES user_accounts (user_id) ON DELETE CASCADE, "video_id" TEXT NOT NULL, "title" TEXT NULL, "slug" TEXT NULL, "thumbnail_url" TEXT NULL, "duration_label" TEXT NULL, "position_ms" INTEGER NOT NULL DEFAULT 0, "duration_ms" INTEGER NULL, "updated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("user_id", "video_id"));
-- 3..14
CREATE TABLE IF NOT EXISTS "search_histories" ("user_id" TEXT NOT NULL REFERENCES user_accounts (user_id) ON DELETE CASCADE, "normalized_query" TEXT NOT NULL, "display_query" TEXT NOT NULL, "last_searched_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("user_id", "normalized_query"));
-- 4..5
CREATE TABLE IF NOT EXISTS "local_libraries" ("id" INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, "name" TEXT NOT NULL, "normalized_name" TEXT NOT NULL, "created_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), "updated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), UNIQUE ("normalized_name"));
-- 4..6
CREATE TABLE IF NOT EXISTS "local_library_videos" ("library_id" INTEGER NOT NULL REFERENCES local_libraries (id) ON DELETE CASCADE, "video_id" TEXT NOT NULL, "title" TEXT NOT NULL, "slug" TEXT NOT NULL, "thumbnail_url" TEXT NULL, "duration_label" TEXT NULL, "published_label" TEXT NULL, "views" INTEGER NULL, "rating" INTEGER NULL, "rating_votes" INTEGER NULL, "added_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("library_id", "video_id"));
-- 5..14
CREATE TABLE IF NOT EXISTS "download_records" ("id" TEXT NOT NULL, "user_id" TEXT NOT NULL REFERENCES user_accounts (user_id) ON DELETE CASCADE, "video_id" TEXT NOT NULL, "title" TEXT NOT NULL, "quality" TEXT NOT NULL, "thumbnail_url" TEXT NULL, "file_name" TEXT NULL, "state" TEXT NOT NULL, "task_id" TEXT NULL, "file_path" TEXT NULL, "bytes_downloaded" INTEGER NOT NULL DEFAULT 0, "total_bytes" INTEGER NULL, "error_message" TEXT NULL, "created_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), "updated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), "completed_at" INTEGER NULL, PRIMARY KEY ("id"), UNIQUE ("user_id", "video_id", "quality"));
-- 6..14
CREATE TABLE IF NOT EXISTS "local_libraries" ("id" INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, "name" TEXT NOT NULL, "normalized_name" TEXT NOT NULL, "seed_key" TEXT NULL, "created_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), "updated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), UNIQUE ("normalized_name"));
-- 6..14
CREATE TABLE IF NOT EXISTS "curated_library_seeds" ("seed_key" TEXT NOT NULL, "pack_version" INTEGER NOT NULL, "dismissed" INTEGER NOT NULL DEFAULT 0 CHECK ("dismissed" IN (0, 1)), "applied_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("seed_key"));
-- 7..14
CREATE TABLE IF NOT EXISTS "local_library_videos" ("library_id" INTEGER NOT NULL REFERENCES local_libraries (id) ON DELETE CASCADE, "video_id" TEXT NOT NULL, "title" TEXT NOT NULL, "slug" TEXT NOT NULL, "thumbnail_url" TEXT NULL, "preview_url" TEXT NULL, "duration_label" TEXT NULL, "published_label" TEXT NULL, "views" INTEGER NULL, "rating" INTEGER NULL, "rating_votes" INTEGER NULL, "added_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("library_id", "video_id"));
-- 8..14
CREATE TABLE IF NOT EXISTS "playback_positions" ("video_id" TEXT NOT NULL, "title" TEXT NULL, "slug" TEXT NULL, "thumbnail_url" TEXT NULL, "duration_label" TEXT NULL, "position_ms" INTEGER NOT NULL DEFAULT 0, "duration_ms" INTEGER NULL, "updated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("video_id"));
-- 9..9
CREATE TABLE IF NOT EXISTS "translation_overrides" ("kind" TEXT NOT NULL, "canonical_name" TEXT NOT NULL, "translation" TEXT NOT NULL, "updated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("kind", "canonical_name"));
-- 10..12
CREATE TABLE IF NOT EXISTS "translation_overrides" ("kind" TEXT NOT NULL, "canonical_name" TEXT NOT NULL, "source_text" TEXT NULL, "video_slug" TEXT NULL, "translation" TEXT NOT NULL, "updated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("kind", "canonical_name"));
-- 10..12
CREATE TABLE IF NOT EXISTS "learned_translations" ("kind" TEXT NOT NULL, "canonical_name" TEXT NOT NULL, "source_text" TEXT NOT NULL, "translation" TEXT NOT NULL, "provider_id" TEXT NULL, "provider_name" TEXT NULL, "video_slug" TEXT NULL, "created_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), "updated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("kind", "canonical_name"));
-- 11..12
CREATE TABLE IF NOT EXISTS "built_in_translation_states" ("kind" TEXT NOT NULL, "canonical_name" TEXT NOT NULL, "introduced_pack_version" INTEGER NOT NULL, "protect_existing_learned" INTEGER NOT NULL DEFAULT 0 CHECK ("protect_existing_learned" IN (0, 1)), "updated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("kind", "canonical_name"));
-- 11..14
CREATE TABLE IF NOT EXISTS "translation_catalog_packs" ("pack_key" TEXT NOT NULL, "pack_version" INTEGER NOT NULL, "applied_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("pack_key"));
-- 12..14
CREATE INDEX idx_playback_positions_updated_at ON playback_positions (updated_at)
-- 12..14
CREATE INDEX idx_download_records_task_id ON download_records (task_id)
-- 12..14
CREATE INDEX idx_download_records_user_state ON download_records (user_id, state)
-- 12..14
CREATE INDEX idx_search_histories_user_last_searched ON search_histories (user_id, last_searched_at)
-- 13..14
CREATE TABLE IF NOT EXISTS "translation_overrides" ("site_id" TEXT NOT NULL DEFAULT 'rule34video', "source_language" TEXT NOT NULL DEFAULT 'en', "target_language" TEXT NOT NULL DEFAULT 'zh-Hans', "kind" TEXT NOT NULL, "canonical_name" TEXT NOT NULL, "source_text" TEXT NULL, "video_slug" TEXT NULL, "translation" TEXT NOT NULL, "updated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("site_id", "kind", "canonical_name", "target_language"));
-- 13..14
CREATE TABLE IF NOT EXISTS "learned_translations" ("site_id" TEXT NOT NULL DEFAULT 'rule34video', "source_language" TEXT NOT NULL DEFAULT 'en', "target_language" TEXT NOT NULL DEFAULT 'zh-Hans', "kind" TEXT NOT NULL, "canonical_name" TEXT NOT NULL, "source_text" TEXT NOT NULL, "translation" TEXT NOT NULL, "provider_id" TEXT NULL, "provider_name" TEXT NULL, "video_slug" TEXT NULL, "created_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), "updated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("site_id", "kind", "canonical_name", "target_language"));
-- 13..14
CREATE TABLE IF NOT EXISTS "built_in_translation_states" ("site_id" TEXT NOT NULL DEFAULT 'rule34video', "source_language" TEXT NOT NULL DEFAULT 'en', "target_language" TEXT NOT NULL DEFAULT 'zh-Hans', "kind" TEXT NOT NULL, "canonical_name" TEXT NOT NULL, "introduced_pack_version" INTEGER NOT NULL, "protect_existing_learned" INTEGER NOT NULL DEFAULT 0 CHECK ("protect_existing_learned" IN (0, 1)), "updated_at" INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)), PRIMARY KEY ("site_id", "kind", "canonical_name", "target_language"));
-- 14..14
CREATE INDEX idx_local_library_videos_video_id ON local_library_videos (video_id)
