-- Features: what change requests do for the business, grouped across every environment by Claude, whatever code they
-- are. A change request belongs to one feature once it is grouped.
CREATE TABLE features (
    id         UUID PRIMARY KEY,
    area       VARCHAR(60)   NOT NULL,
    name       VARCHAR(120)  NOT NULL,
    problem    VARCHAR(1000) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

-- What the environment says about each change request besides its summary: the plan that was approved (its business
-- part) and the tokens each model used building it, both as JSON.
ALTER TABLE change_requests ADD COLUMN plan TEXT;
ALTER TABLE change_requests ADD COLUMN token_usage TEXT;
ALTER TABLE change_requests ADD COLUMN feature_id UUID REFERENCES features (id) ON DELETE SET NULL;
-- Why it couldn't be grouped, the last time it was tried.
ALTER TABLE change_requests ADD COLUMN grouping_problem VARCHAR(500);
CREATE INDEX ix_change_requests_feature ON change_requests (feature_id);
