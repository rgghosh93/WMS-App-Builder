-- Documents people attach to a change request's conversation, such as a requirements document that already says what
-- to build. The conversation refers to them by id; the agent is sent them with what was said.
-- What kinds are allowed is checked by the server, which reads each one when it is attached.
CREATE TABLE builder_documents (
    id          UUID          NOT NULL,
    change_id   UUID          NOT NULL,
    -- PDF, WORD or TEXT.
    kind        VARCHAR(10)   NOT NULL,
    name        VARCHAR(200),
    size_bytes  INTEGER       NOT NULL,
    pages       INTEGER,
    -- The file as it was attached, base64.
    original    TEXT          NOT NULL,
    -- What the agent reads of a Word or text document; a PDF is sent as it is.
    readable    TEXT,
    added_by    VARCHAR(40)   NOT NULL,
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_builder_documents PRIMARY KEY (id),
    CONSTRAINT fk_builder_documents_change FOREIGN KEY (change_id) REFERENCES builder_changes (id) ON DELETE CASCADE
);
CREATE INDEX ix_builder_documents_change ON builder_documents (change_id);
