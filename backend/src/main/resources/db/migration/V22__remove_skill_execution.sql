DELETE FROM tb_agent_event WHERE type IN ('script.started', 'script.finished', 'artifact.created');
ALTER TABLE tb_agent_event DROP CONSTRAINT tb_agent_event_type_check;
ALTER TABLE tb_agent_event ADD CONSTRAINT tb_agent_event_type_check CHECK (type IN (
    'reply_job.queued','reply_attempt.started','reply_job.retry_wait','reply_job.succeeded',
    'reply_job.failed','reply_job.cancelled','model.started','model.finished','model.text.delta',
    'tool.started','tool.finished','context.compacted','skill.loaded'));

DROP TABLE tb_artifact;
DROP TABLE tb_skill_execution;

-- All published versions (including unavailable and logically deleted Skills) retain their quota.
UPDATE tb_skill_quota q SET used_bytes = (
    SELECT COALESCE(sum(v.size_bytes), 0)
    FROM tb_skill_version v JOIN tb_skill s ON s.id = v.skill_id
    WHERE s.owner_id = q.owner_id
);
