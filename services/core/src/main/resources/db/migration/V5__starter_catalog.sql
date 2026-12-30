-- The versions of the starter catalogue (a file in the application) that this database already has.
CREATE TABLE core.starter_catalog (
    sha256    text PRIMARY KEY,
    loaded_at timestamptz NOT NULL DEFAULT now()
);
