CREATE UNIQUE INDEX jq_one_active ON jq_plan_version(outing_id) WHERE state='ACTIVE';
