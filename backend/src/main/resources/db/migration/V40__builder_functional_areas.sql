-- The functional area of the WMS a change request is about, like Receiving or Picking: chosen with its plan, so the
-- App Builder can list change requests by area.
ALTER TABLE builder_changes ADD COLUMN functional_area VARCHAR(40);
