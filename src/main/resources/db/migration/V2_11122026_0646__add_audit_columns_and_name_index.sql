-- =====================================================================
-- V2 : kolom audit + index untuk query findByName (GET /api/books?name=)
-- =====================================================================

ALTER TABLE book
    ADD COLUMN IF NOT EXISTS created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now();

CREATE INDEX IF NOT EXISTS idx_book_name ON book (name);
