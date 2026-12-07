-- Pictures people add to a change request's conversation, usually screenshots of WMS screens, to show what they mean.
-- The conversation refers to them by id; the agent is sent them with what was said.
CREATE TABLE builder_images (
    id          UUID          NOT NULL,
    change_id   UUID          NOT NULL,
    media_type  VARCHAR(20)   NOT NULL,
    name        VARCHAR(200),
    size_bytes  INTEGER       NOT NULL,
    -- The picture, base64.
    data        TEXT          NOT NULL,
    added_by    VARCHAR(40)   NOT NULL,
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_builder_images PRIMARY KEY (id),
    CONSTRAINT fk_builder_images_change FOREIGN KEY (change_id) REFERENCES builder_changes (id) ON DELETE CASCADE,
    CONSTRAINT ck_builder_images_type CHECK (media_type IN ('image/png', 'image/jpeg', 'image/gif', 'image/webp'))
);
CREATE INDEX ix_builder_images_change ON builder_images (change_id);
