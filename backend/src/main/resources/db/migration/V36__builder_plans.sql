-- A change request is planned before it is built: the agent asks its questions, looks into the WMS and proposes a plan,
-- and builds only once the person approves it. The plan itself is in the conversation; this is which one was approved.
ALTER TABLE builder_changes ADD COLUMN plan_call_id VARCHAR(100);
ALTER TABLE builder_changes ADD COLUMN plan_approved_by VARCHAR(40);
ALTER TABLE builder_changes ADD COLUMN plan_approved_at TIMESTAMP WITH TIME ZONE;

-- Change requests from before plans were built straight away; they carry on building.
UPDATE builder_changes SET plan_approved_at = created_at;

-- The person who asked is told when a plan is ready to read.
ALTER TABLE builder_changes DROP CONSTRAINT ck_builder_changes_attention;
ALTER TABLE builder_changes ADD CONSTRAINT ck_builder_changes_attention
    CHECK (attention IN ('FINISHED', 'QUESTIONS', 'PROBLEM', 'TESTS_PASSED', 'TESTS_FAILED', 'PLAN_READY'));
