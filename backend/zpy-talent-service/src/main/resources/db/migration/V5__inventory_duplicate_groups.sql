-- The per-row blocker is retained. Large groups share a stable pointer within one revision.
ALTER TABLE talent_svc.talent_inventory_issues
  ADD COLUMN group_staging_id BIGINT,
  ADD COLUMN group_size INTEGER,
  ADD CONSTRAINT ck_inv_duplicate_group CHECK (
    (group_staging_id IS NULL AND group_size IS NULL)
    OR (group_staging_id IS NOT NULL AND group_size IS NOT NULL AND group_size > 0
        AND rule_code = 'R02_DUPLICATE_KEY' AND staging_row_id IS NOT NULL)
  );

CREATE INDEX idx_inv_issues_duplicate_members
  ON talent_svc.talent_inventory_issues(company_id, batch_id, revision, group_staging_id, staging_row_id)
  WHERE rule_code = 'R02_DUPLICATE_KEY' AND group_staging_id IS NOT NULL;

CREATE INDEX idx_inv_issues_staging
  ON talent_svc.talent_inventory_issues(batch_id, revision, staging_row_id);

-- Retain each approved import as a source even if an identical project already exists.
CREATE TABLE talent_svc.talent_project_import_sources (
    project_id BIGINT NOT NULL REFERENCES talent_svc.talent_employee_projects(id),
    batch_id BIGINT NOT NULL REFERENCES talent_svc.talent_inventory_batches(id),
    revision INTEGER NOT NULL,
    staging_row_id BIGINT NOT NULL REFERENCES talent_svc.talent_inventory_staging_rows(id),
    PRIMARY KEY (project_id,batch_id,revision)
);
CREATE TRIGGER trg_project_import_source_append_only
  BEFORE UPDATE OR DELETE ON talent_svc.talent_project_import_sources
  FOR EACH ROW EXECUTE FUNCTION talent_svc.reject_append_only_mutation();
