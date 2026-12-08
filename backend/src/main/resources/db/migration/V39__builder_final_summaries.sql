-- The final summary of an accepted change request: in business terms, what was built, how to put it to use and how to
-- test it. Written by Claude when someone asks for it, and kept with the change request.
ALTER TABLE builder_changes ADD COLUMN summary_state VARCHAR(20);
-- The summary as JSON; an earlier one stays while a new one is written, and if writing it again fails.
ALTER TABLE builder_changes ADD COLUMN summary TEXT;
ALTER TABLE builder_changes ADD COLUMN summary_by VARCHAR(40);
ALTER TABLE builder_changes ADD COLUMN summary_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE builder_changes ADD COLUMN summary_problem VARCHAR(500);
ALTER TABLE builder_changes ADD CONSTRAINT ck_builder_changes_summary_state
    CHECK (summary_state IN ('WRITING', 'READY', 'FAILED'));
