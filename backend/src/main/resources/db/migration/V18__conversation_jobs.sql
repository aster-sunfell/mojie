-- Direct chapter jobs submitted after V6 may still have no conversation.
DROP TRIGGER conversation_run_terminal ON tb_agent_run;
DROP FUNCTION conversation_run_terminal();
INSERT INTO tb_conversation(id,project_id,title,last_seq,model_id,model_config,created_at,updated_at)
 SELECT id,project_id,left(instruction,30),1 + (analysis IS NOT NULL)::int,model_id,config_snapshot,queued_at,updated_at
 FROM tb_agent_run WHERE conversation_id IS NULL;
INSERT INTO tb_conversation_message(id,conversation_id,seq,role,content,status,created_at)
 SELECT md5(id::text||':user')::uuid,id,1,'USER',instruction,status,queued_at FROM tb_agent_run WHERE conversation_id IS NULL
 UNION ALL SELECT md5(id::text||':assistant')::uuid,id,2,'ASSISTANT',analysis,status,finished_at FROM tb_agent_run
 WHERE conversation_id IS NULL AND analysis IS NOT NULL;
UPDATE tb_agent_run r SET conversation_id=r.id,trigger_message_id=m.id,input_boundary=0
 FROM tb_conversation_message m WHERE r.conversation_id IS NULL AND m.conversation_id=r.id AND m.seq=1;
UPDATE tb_conversation_message m SET run_id=r.id FROM tb_agent_run r
 WHERE r.id=m.conversation_id AND m.run_id IS NULL AND m.id IN (
   md5(r.id::text||':user')::uuid,md5(r.id::text||':assistant')::uuid);
UPDATE tb_conversation c SET active_run_id=r.id FROM tb_agent_run r
 WHERE r.conversation_id=c.id AND r.status IN ('QUEUED','RUNNING');
UPDATE tb_agent_message m SET conversation_id=r.conversation_id FROM tb_agent_run r
 WHERE m.run_id=r.id AND m.conversation_id IS NULL;

ALTER TABLE tb_agent_run RENAME TO tb_conversation_reply_job;
ALTER TABLE tb_conversation_reply_job RENAME COLUMN input_boundary TO history_through_seq;
ALTER TABLE tb_conversation_reply_job RENAME COLUMN retry_of TO retry_of_job_id;
ALTER TABLE tb_project RENAME COLUMN active_run_id TO active_reply_job_id;
ALTER TABLE tb_conversation RENAME COLUMN active_run_id TO active_reply_job_id;
ALTER TABLE tb_conversation_reply_job
 ALTER COLUMN conversation_id SET NOT NULL, ALTER COLUMN trigger_message_id SET NOT NULL,
 ALTER COLUMN history_through_seq SET NOT NULL,
 DROP COLUMN task_type, DROP COLUMN analysis_only, DROP COLUMN target_chapter_id, DROP COLUMN base_version, DROP COLUMN base_content,
 DROP COLUMN context_chapter_id, DROP COLUMN context_content, DROP COLUMN context_version,
 DROP COLUMN instruction, DROP COLUMN analysis, DROP COLUMN created_at;
CREATE INDEX tb_reply_job_project_queued ON tb_conversation_reply_job(project_id,queued_at DESC,id DESC);
CREATE UNIQUE INDEX tb_reply_job_reply_message ON tb_conversation_message(run_id)
 WHERE role='ASSISTANT';

-- Existing non-empty conversations may have a user-authored title.
ALTER TABLE tb_conversation ADD COLUMN title_source text NOT NULL DEFAULT 'TEMPORARY'
 CHECK (title_source IN ('TEMPORARY','AI','MANUAL'));
UPDATE tb_conversation SET title_source='MANUAL' WHERE last_seq>0 OR title<>'新对话';

CREATE TABLE tb_conversation_title_job (
 id uuid PRIMARY KEY DEFAULT uuidv7(),
 conversation_id uuid NOT NULL UNIQUE REFERENCES tb_conversation(id),
 source_message_id uuid,
 FOREIGN KEY(conversation_id,source_message_id) REFERENCES tb_conversation_message(conversation_id,id),
 model_id text NOT NULL, config_snapshot jsonb NOT NULL,
 status text NOT NULL DEFAULT 'WAITING_FOR_MESSAGE' CHECK(status IN ('WAITING_FOR_MESSAGE','QUEUED','RUNNING','SUCCEEDED','FAILED','SKIPPED')),
 attempt_count integer NOT NULL DEFAULT 0 CHECK(attempt_count>=0),
 created_at timestamptz NOT NULL DEFAULT now(), queued_at timestamptz, started_at timestamptz, finished_at timestamptz,
 error_code text, error_detail text,
 CHECK ((status='WAITING_FOR_MESSAGE') = (source_message_id IS NULL)),
 CHECK ((status='WAITING_FOR_MESSAGE') = (queued_at IS NULL))
);
INSERT INTO tb_conversation_title_job(conversation_id,model_id,config_snapshot)
 SELECT id,model_id,model_config FROM tb_conversation WHERE last_seq=0;
CREATE INDEX tb_title_job_pending ON tb_conversation_title_job(queued_at,id) WHERE status IN ('QUEUED','RUNNING');
ALTER TABLE tb_conversation_title_job ENABLE ROW LEVEL SECURITY;
CREATE POLICY owned ON tb_conversation_title_job USING (conversation_id IN (SELECT id FROM tb_conversation));
GRANT SELECT,INSERT,UPDATE,DELETE ON tb_conversation_title_job TO mojie_tenant;
