ALTER TABLE jq_expense ADD COLUMN kind varchar(16) NOT NULL DEFAULT 'SET';
ALTER TABLE jq_leg ALTER COLUMN seconds DROP NOT NULL;
CREATE INDEX jq_preference_fresh ON jq_preference(owner_id,agreed_at);
CREATE INDEX jq_expense_item ON jq_expense(outing_id,item_id,seq);
CREATE INDEX jq_review_due ON jq_reminder(state,due_at);
