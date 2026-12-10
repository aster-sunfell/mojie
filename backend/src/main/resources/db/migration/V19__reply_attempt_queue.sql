ALTER TABLE tb_conversation_reply_job DROP CONSTRAINT tb_agent_run_status_check,
 DROP CONSTRAINT tb_agent_run_terminal_chk;
ALTER TABLE tb_conversation_reply_job ADD CHECK (status IN ('QUEUED','RUNNING','RETRY_WAIT','SUCCEEDED','FAILED','CANCELLED')),
 ADD CHECK ((status IN ('SUCCEEDED','FAILED','CANCELLED')) = (finished_at IS NOT NULL)),
 ADD COLUMN next_attempt_at timestamptz NOT NULL DEFAULT now(),
 ADD COLUMN current_attempt_id uuid;
ALTER TABLE tb_conversation_reply_job RENAME COLUMN deadline_at TO job_deadline_at;
CREATE TABLE tb_conversation_reply_attempt (
 id uuid PRIMARY KEY DEFAULT uuidv7(),
 job_id uuid NOT NULL REFERENCES tb_conversation_reply_job(id),
 attempt_no integer NOT NULL CHECK (attempt_no BETWEEN 1 AND 3),
 worker_id uuid, status text NOT NULL CHECK(status IN ('RUNNING','SUCCEEDED','FAILED','CANCELLED','INTERRUPTED')),
 started_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 lease_expires_at timestamptz NOT NULL, finished_at timestamptz, error_code text,
 CHECK ((status='RUNNING') = (finished_at IS NULL)),
 UNIQUE(job_id,attempt_no), UNIQUE(job_id,id)
);
-- Preserve prior traces and make an interrupted V18 execution immediately recoverable.
INSERT INTO tb_conversation_reply_attempt(job_id,attempt_no,worker_id,status,started_at,lease_expires_at,finished_at,error_code)
 SELECT id,1,process_instance_id,status,coalesce(started_at,queued_at),now(),finished_at,error_code
 FROM tb_conversation_reply_job j WHERE status IN ('RUNNING','SUCCEEDED') OR started_at IS NOT NULL
    OR EXISTS (SELECT 1 FROM tb_agent_model_call c WHERE c.run_id=j.id);
UPDATE tb_conversation_reply_job j SET current_attempt_id=a.id
 FROM tb_conversation_reply_attempt a WHERE a.job_id=j.id;
ALTER TABLE tb_conversation_reply_job DROP COLUMN process_instance_id,
 ADD FOREIGN KEY(id,current_attempt_id) REFERENCES tb_conversation_reply_attempt(job_id,id);
DROP INDEX tb_agent_run_active_deadline_idx;
CREATE INDEX tb_reply_job_deadline ON tb_conversation_reply_job(job_deadline_at,id) WHERE status IN ('QUEUED','RUNNING','RETRY_WAIT');
CREATE INDEX tb_reply_job_ready ON tb_conversation_reply_job(next_attempt_at,queued_at,id) WHERE status IN ('QUEUED','RETRY_WAIT');
CREATE INDEX tb_reply_attempt_expiry ON tb_conversation_reply_attempt(lease_expires_at) WHERE status='RUNNING';
ALTER TABLE tb_agent_model_call ADD COLUMN attempt_id uuid;
UPDATE tb_agent_model_call c SET attempt_id=j.current_attempt_id FROM tb_conversation_reply_job j WHERE j.id=c.run_id;
ALTER TABLE tb_agent_model_call ALTER COLUMN attempt_id SET NOT NULL, ADD FOREIGN KEY(run_id,attempt_id) REFERENCES tb_conversation_reply_attempt(job_id,id);
ALTER TABLE tb_conversation_reply_attempt ENABLE ROW LEVEL SECURITY;
CREATE POLICY owned ON tb_conversation_reply_attempt USING(job_id IN (SELECT id FROM tb_conversation_reply_job));
GRANT SELECT,INSERT,UPDATE,DELETE ON tb_conversation_reply_attempt TO mojie_tenant;
ALTER TABLE tb_agent_event DROP CONSTRAINT tb_agent_event_type_check;
ALTER TABLE tb_agent_event ADD CHECK(type IN (
 'run.queued','run.started','run.retry_wait','model.started','model.finished','model.text.delta','tool.started','tool.finished',
 'run.succeeded','run.failed','run.cancelled','context.compacted','skill.loaded','script.started','script.finished','artifact.created'));
