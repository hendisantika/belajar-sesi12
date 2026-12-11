-- =====================================================================
-- V1 : skema awal Book REST API
-- Penamaan : Vx_DDMMYYYY_HHMM__description.sql
--   -> Flyway membaca versi "1.11122026.0645" (underscore = titik)
-- =====================================================================

-- Sequence untuk Book.id (Hibernate @SequenceGenerator, allocationSize = 50)
CREATE SEQUENCE IF NOT EXISTS book_seq
    START WITH 1
    INCREMENT BY 50;

CREATE TABLE IF NOT EXISTS book
(
    id          BIGINT       NOT NULL,
    name        VARCHAR(255),
    description VARCHAR(255),
    CONSTRAINT pk_book PRIMARY KEY (id)
);

-- @ElementCollection tags -> tabel "tag"
CREATE TABLE IF NOT EXISTS tag
(
    book_id BIGINT NOT NULL,
    value   VARCHAR(255),
    CONSTRAINT fk_tag_book FOREIGN KEY (book_id) REFERENCES book (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_tag_book_id ON tag (book_id);
