-- Two works for the takes in endpoints.json. remove.sql deletes them.
INSERT INTO core.media (id, kind, title, creators, tags, popularity, search_title, search_titles, search_text)
VALUES ('00000000-0000-4000-8000-000000000001', 'BOOK', 'Scan One', '{}', '{}', 0, 'scan one', '| scan one |', '| scan one |'),
       ('00000000-0000-4000-8000-000000000002', 'BOOK', 'Scan Two', '{}', '{}', 0, 'scan two', '| scan two |', '| scan two |');
