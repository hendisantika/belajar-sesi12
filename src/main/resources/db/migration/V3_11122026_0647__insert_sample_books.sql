-- =====================================================================
-- V3 : data contoh (seed) agar endpoint langsung bisa dicoba
-- id memakai nextval('book_seq') supaya tidak bentrok dengan Hibernate
-- =====================================================================

WITH naruto AS (
    INSERT INTO book (id, name, description)
        VALUES (nextval('book_seq'), 'Naruto', 'Shinobi story')
        RETURNING id),
     onepiece AS (
         INSERT INTO book (id, name, description)
             VALUES (nextval('book_seq'), 'One Piece', 'Pirate adventure')
             RETURNING id)
INSERT
INTO tag (book_id, value)
SELECT id, t
FROM naruto,
     unnest(ARRAY ['manga', 'ninja']) AS t
UNION ALL
SELECT id, t
FROM onepiece,
     unnest(ARRAY ['manga', 'pirate']) AS t;
