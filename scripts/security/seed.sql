-- An empty catalog, so that every scan finds the same, and two works for the takes in endpoints.json. The media sources are
-- switched off during the scan, so nothing else fills it.
TRUNCATE core.media, core.answered_search CASCADE;
INSERT INTO core.media (id, kind, title, creators, tags, popularity, search_title, search_titles, search_text)
VALUES ('00000000-0000-4000-8000-000000000001', 'BOOK', 'Scan One', '{}', '{}', 0, 'scan one', '| scan one |', '| scan one |'),
       ('00000000-0000-4000-8000-000000000002', 'BOOK', 'Scan Two', '{}', '{}', 0, 'scan two', '| scan two |', '| scan two |');
