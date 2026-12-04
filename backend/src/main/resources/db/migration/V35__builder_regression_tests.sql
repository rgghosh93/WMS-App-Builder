-- Regression tests a person can run on a change request before accepting it: every server and screen test, on the
-- change as it was then. Run only when someone asks; the result is kept with the change request.
ALTER TABLE builder_changes ADD COLUMN tests_state VARCHAR(20);
ALTER TABLE builder_changes ADD COLUMN tests_commit VARCHAR(64);
ALTER TABLE builder_changes ADD COLUMN tests_started_by VARCHAR(40);
ALTER TABLE builder_changes ADD COLUMN tests_started_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE builder_changes ADD COLUMN tests_finished_at TIMESTAMP WITH TIME ZONE;
-- What came of them, as JSON: for the server and for the screens, how many passed and failed, and which.
ALTER TABLE builder_changes ADD COLUMN tests_report TEXT;
ALTER TABLE builder_changes ADD CONSTRAINT ck_builder_changes_tests_state
    CHECK (tests_state IN ('RUNNING', 'PASSED', 'FAILED', 'STOPPED'));

-- Whoever asked for the change is told when the tests finish.
ALTER TABLE builder_changes DROP CONSTRAINT ck_builder_changes_attention;
ALTER TABLE builder_changes ADD CONSTRAINT ck_builder_changes_attention
    CHECK (attention IN ('FINISHED', 'QUESTIONS', 'PROBLEM', 'TESTS_PASSED', 'TESTS_FAILED'));
