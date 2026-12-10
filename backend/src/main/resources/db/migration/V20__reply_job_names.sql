ALTER TABLE tb_agent_run_chapter_view RENAME TO tb_reply_job_chapter_view;
ALTER TABLE tb_run_skill RENAME TO tb_reply_job_skill;

ALTER TABLE tb_conversation_message RENAME COLUMN run_id TO reply_job_id;
ALTER TABLE tb_conversation_compaction RENAME COLUMN run_id TO reply_job_id;
ALTER TABLE tb_agent_model_call RENAME COLUMN run_id TO reply_job_id;
ALTER TABLE tb_agent_message RENAME COLUMN run_id TO reply_job_id;
ALTER TABLE tb_agent_step RENAME COLUMN run_id TO reply_job_id;
ALTER TABLE tb_agent_event RENAME COLUMN run_id TO reply_job_id;
ALTER TABLE tb_agent_input_snapshot RENAME COLUMN run_id TO reply_job_id;
ALTER TABLE tb_agent_output RENAME COLUMN run_id TO reply_job_id;
ALTER TABLE tb_agent_context_item RENAME COLUMN run_id TO reply_job_id;
ALTER TABLE tb_reply_job_chapter_view RENAME COLUMN run_id TO reply_job_id;
ALTER TABLE tb_edit_proposal RENAME COLUMN run_id TO reply_job_id;
ALTER TABLE tb_reply_job_skill RENAME COLUMN run_id TO reply_job_id;
ALTER TABLE tb_skill_execution RENAME COLUMN run_id TO reply_job_id;
ALTER TABLE tb_artifact RENAME COLUMN run_id TO reply_job_id;

-- RENAME preserves references and RLS policies. PostgreSQL retains old constraint names,
-- including PG18's generated NOT NULL names. Renaming a constraint renames its backing index.
DO $$
DECLARE
    item record;
    new_name text;
BEGIN
    FOR item IN
        SELECT conrelid::regclass AS relation, conname
          FROM pg_constraint
         WHERE connamespace = current_schema()::regnamespace AND conname ~ '(^|_)run(_|$)'
           AND conrelid IN ('tb_project'::regclass, 'tb_conversation'::regclass,
             'tb_conversation_reply_job'::regclass, 'tb_conversation_message'::regclass,
             'tb_conversation_compaction'::regclass, 'tb_agent_model_call'::regclass,
             'tb_agent_message'::regclass, 'tb_agent_step'::regclass, 'tb_agent_event'::regclass,
             'tb_agent_input_snapshot'::regclass, 'tb_agent_output'::regclass,
             'tb_agent_context_item'::regclass, 'tb_reply_job_chapter_view'::regclass,
             'tb_edit_proposal'::regclass, 'tb_reply_job_skill'::regclass,
             'tb_skill_execution'::regclass, 'tb_artifact'::regclass)
    LOOP
        new_name := replace(replace(item.conname, 'tb_agent_run', 'tb_reply_job'), '_run_', '_reply_job_');
        EXECUTE format('ALTER TABLE %s RENAME CONSTRAINT %I TO %I', item.relation, item.conname, new_name);
    END LOOP;
END $$;

ALTER INDEX tb_agent_context_item_run_tool_idx RENAME TO tb_agent_context_item_reply_job_tool_idx;
ALTER INDEX tb_agent_message_run_call_idx RENAME TO tb_agent_message_reply_job_call_idx;
ALTER INDEX tb_agent_run_chapter_view_order_idx RENAME TO tb_reply_job_chapter_view_order_idx;
ALTER INDEX tb_agent_step_run_call_idx RENAME TO tb_agent_step_reply_job_call_idx;
ALTER INDEX tb_agent_step_run_started_idx RENAME TO tb_agent_step_reply_job_started_idx;
ALTER INDEX tb_agent_run_conversation_idx RENAME TO tb_reply_job_conversation_idx;

-- Change replayable records in place. Event cursors and output references keep their original seq.
ALTER TABLE tb_agent_event DROP CONSTRAINT tb_agent_event_type_check;
UPDATE tb_agent_event e SET payload = e.payload || jsonb_build_object('attemptId', a.id)
  FROM tb_conversation_reply_attempt a
 WHERE e.reply_job_id = a.job_id AND a.attempt_no = 1
   AND e.type = 'run.started' AND NOT (e.payload ? 'attemptId');
UPDATE tb_agent_event
   SET type = CASE WHEN type = 'run.started' THEN 'reply_attempt.started'
                   ELSE 'reply_job.' || split_part(type, '.', 2) END
 WHERE type IN ('run.queued', 'run.started', 'run.retry_wait', 'run.succeeded', 'run.failed', 'run.cancelled');
ALTER TABLE tb_agent_event ADD CONSTRAINT tb_agent_event_type_check CHECK (type IN (
    'reply_job.queued','reply_attempt.started','reply_job.retry_wait','reply_job.succeeded','reply_job.failed','reply_job.cancelled',
    'model.started','model.finished','model.text.delta','tool.started','tool.finished',
    'context.compacted','skill.loaded','script.started','script.finished','artifact.created'));

UPDATE tb_conversation_reply_job SET config_snapshot =
    (config_snapshot - 'runTimeoutSeconds') || jsonb_build_object('jobTimeoutSeconds', config_snapshot->'runTimeoutSeconds')
 WHERE config_snapshot ? 'runTimeoutSeconds';
UPDATE tb_conversation_title_job SET config_snapshot =
    (config_snapshot - 'runTimeoutSeconds') || jsonb_build_object('jobTimeoutSeconds', config_snapshot->'runTimeoutSeconds')
 WHERE config_snapshot ? 'runTimeoutSeconds';
UPDATE tb_conversation SET model_config =
    (model_config - 'runTimeoutSeconds') || jsonb_build_object('jobTimeoutSeconds', model_config->'runTimeoutSeconds')
 WHERE model_config ? 'runTimeoutSeconds';

UPDATE tb_conversation_reply_job SET error_code='REPLY_JOB_TIMEOUT' WHERE error_code='RUN_TIMEOUT';
UPDATE tb_conversation_reply_attempt SET error_code='REPLY_JOB_TIMEOUT' WHERE error_code='RUN_TIMEOUT';
UPDATE tb_conversation_title_job SET error_code='REPLY_JOB_TIMEOUT' WHERE error_code='RUN_TIMEOUT';
UPDATE tb_agent_model_call SET error_code='REPLY_JOB_TIMEOUT' WHERE error_code='RUN_TIMEOUT';
UPDATE tb_agent_step SET error_code='REPLY_JOB_TIMEOUT' WHERE error_code='RUN_TIMEOUT';
UPDATE tb_agent_event SET payload=jsonb_set(payload,'{errorCode}','"REPLY_JOB_TIMEOUT"')
 WHERE payload->>'errorCode'='RUN_TIMEOUT';
