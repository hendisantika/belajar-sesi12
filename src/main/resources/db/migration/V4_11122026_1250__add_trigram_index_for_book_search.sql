-- =====================================================================
-- V4 : index trigram untuk dynamic query GET /api/books
--      (name / description "contains", case-insensitive -> lower(x) LIKE '%..%')
--      B-tree biasa tidak bisa dipakai untuk LIKE '%..%'; GIN + pg_trgm bisa.
--      pg_trgm = trusted extension (PG13+): cukup owner database, tidak perlu superuser.
-- =====================================================================

CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE INDEX IF NOT EXISTS idx_book_name_trgm
    ON book USING gin (lower(name) gin_trgm_ops);

CREATE INDEX IF NOT EXISTS idx_book_description_trgm
    ON book USING gin (lower(description) gin_trgm_ops);

-- filter ?tag= : lower(value) = ? lewat subquery EXISTS per book_id
CREATE INDEX IF NOT EXISTS idx_tag_book_id_lower_value
    ON tag (book_id, lower(value));
