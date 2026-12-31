ALTER TABLE talent_svc.talent_dev_communications
  ADD COLUMN action_key VARCHAR(128),
  ADD COLUMN confirmed_revision INT,
  ADD COLUMN client_event_id VARCHAR(80),
  ADD COLUMN previous_manager_event_id BIGINT,
  ADD COLUMN action_status VARCHAR(16),
  ADD COLUMN owner_role VARCHAR(16),
  ADD COLUMN review_result VARCHAR(1000),
  ADD CONSTRAINT fk_comm_revision FOREIGN KEY(plan_id,confirmed_revision)
    REFERENCES talent_svc.talent_dev_plan_revisions(plan_id,revision),
  ADD CONSTRAINT ck_action_followup CHECK (
    (action_key IS NULL AND confirmed_revision IS NULL AND client_event_id IS NULL
     AND previous_manager_event_id IS NULL AND action_status IS NULL AND owner_role IS NULL AND review_result IS NULL)
    OR (action_key IS NOT NULL AND confirmed_revision IS NOT NULL AND confirmed_revision>0 AND client_event_id IS NOT NULL
      AND ((feedback_source='EMPLOYEE_SELF' AND manager_summary IS NULL AND action_status IS NULL AND owner_role IS NULL
            AND next_review_date IS NULL AND review_result IS NULL AND previous_manager_event_id IS NULL)
        OR (feedback_source='MANAGER_RECORDED' AND manager_summary IS NOT NULL
            AND owner_role IS NOT NULL AND owner_role IN ('EMPLOYEE','MANAGER') AND action_status IS NOT NULL
            AND ((action_status='DONE' AND review_result IS NOT NULL AND next_review_date IS NULL)
              OR (action_status IN ('IN_PROGRESS','BLOCKED') AND next_review_date IS NOT NULL))))));
CREATE UNIQUE INDEX uk_action_client_event ON talent_svc.talent_dev_communications
  (company_id,plan_id,author_user_id,client_event_id) WHERE client_event_id IS NOT NULL;
CREATE INDEX idx_action_history ON talent_svc.talent_dev_communications
  (company_id,plan_id,confirmed_revision,action_key,id) WHERE action_key IS NOT NULL;
