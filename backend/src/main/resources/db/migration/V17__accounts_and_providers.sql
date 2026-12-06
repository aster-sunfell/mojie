CREATE TABLE tb_user (
    id uuid PRIMARY KEY DEFAULT uuidv7(),
    username text NOT NULL CHECK (username = btrim(username) AND length(username) BETWEEN 1 AND 100),
    password_hash text,
    enabled boolean NOT NULL DEFAULT true,
    failed_logins integer NOT NULL DEFAULT 0,
    login_after timestamptz,
    CHECK (NOT enabled OR password_hash LIKE '$argon2id$%'),
    CHECK (NOT enabled OR password_hash IS NOT NULL),
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX tb_user_login ON tb_user(lower(username));
-- An operator explicitly activates this account to claim the former single-author library.
INSERT INTO tb_user(id, username, enabled)
VALUES ('00000000-0000-4000-8000-000000000001', 'legacy-owner', false);

CREATE FUNCTION mojie_owner() RETURNS uuid LANGUAGE sql STABLE AS $$
    SELECT nullif(current_setting('mojie.user_id', true), '')::uuid
$$;

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['tb_project','tb_agent_run','tb_skill','tb_skill_upload','tb_skill_quota','tb_model_metadata_cache'] LOOP
        EXECUTE format('ALTER TABLE %I ADD COLUMN owner_id uuid NOT NULL REFERENCES tb_user(id)
            DEFAULT %L::uuid', t, '00000000-0000-4000-8000-000000000001');
        -- Direct maintenance imports belong to the reserved legacy account. Web sessions
        -- always have a restricted role and an explicit user, enforced by the policy below.
        EXECUTE format('ALTER TABLE %I ALTER owner_id SET DEFAULT coalesce(mojie_owner(),
            %L::uuid)', t, '00000000-0000-4000-8000-000000000001');
    END LOOP;
END $$;
ALTER TABLE tb_agent_run DROP CONSTRAINT tb_agent_run_idempotency_key;
ALTER TABLE tb_agent_run ADD CONSTRAINT tb_agent_run_idempotency_key UNIQUE(owner_id,client_request_id);
ALTER TABLE tb_project ADD UNIQUE(owner_id,id);
ALTER TABLE tb_agent_run ADD FOREIGN KEY(owner_id,project_id) REFERENCES tb_project(owner_id,id);
DROP INDEX tb_skill_enabled_name;
CREATE UNIQUE INDEX tb_skill_enabled_name ON tb_skill(owner_id,name) WHERE enabled AND deleted_at IS NULL;
CREATE INDEX tb_project_owner_updated ON tb_project(owner_id,updated_at DESC,id DESC) WHERE deleted_at IS NULL;
ALTER TABLE tb_skill_quota DROP CONSTRAINT tb_skill_quota_pkey;
ALTER TABLE tb_skill_quota ADD PRIMARY KEY(owner_id);

CREATE TABLE tb_provider (
    id uuid PRIMARY KEY, owner_id uuid NOT NULL DEFAULT mojie_owner() REFERENCES tb_user(id),
    name text NOT NULL, base_url text NOT NULL, api_path text NOT NULL, model_id text NOT NULL,
    context_tokens integer CHECK(context_tokens > 0), secret bytea NOT NULL,
    key_version integer NOT NULL DEFAULT 1, revision bigint NOT NULL DEFAULT 1,
    is_default boolean NOT NULL DEFAULT false, updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX tb_provider_default ON tb_provider(owner_id) WHERE is_default;
CREATE TABLE tb_provider_import (
    owner_id uuid PRIMARY KEY DEFAULT mojie_owner() REFERENCES tb_user(id)
);

DO $$
DECLARE t text; p record;
BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname='mojie_tenant') THEN
        CREATE ROLE mojie_tenant NOLOGIN NOBYPASSRLS;
    END IF;
    EXECUTE format('GRANT mojie_tenant TO %I', current_user);
    EXECUTE format('GRANT USAGE ON SCHEMA %I TO mojie_tenant', current_schema());
    FOREACH t IN ARRAY ARRAY['tb_project','tb_agent_run','tb_skill','tb_skill_upload','tb_skill_quota',
                              'tb_provider','tb_provider_import','tb_model_metadata_cache'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',t);
        EXECUTE format('CREATE POLICY owned ON %I USING (owner_id=mojie_owner())',t);
        EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON %I TO mojie_tenant',t);
    END LOOP;
    -- A child is visible through its parent. The same predicate guards writes.
    FOR p IN SELECT * FROM (VALUES
        ('tb_chapter','project_id','tb_project'),('tb_setting','project_id','tb_project'),
        ('tb_conversation','project_id','tb_project'),('tb_edit_proposal','project_id','tb_project'),
        ('tb_chapter_revision','chapter_id','tb_chapter'),('tb_chapter_revision_review','chapter_id','tb_chapter'),
        ('tb_setting_revision','setting_id','tb_setting'),('tb_conversation_message','conversation_id','tb_conversation'),
        ('tb_conversation_compaction','conversation_id','tb_conversation'),('tb_agent_run_chapter_view','run_id','tb_agent_run'),
        ('tb_agent_context_item','run_id','tb_agent_run'),('tb_agent_event','run_id','tb_agent_run'),
        ('tb_agent_model_call','run_id','tb_agent_run'),('tb_agent_message','run_id','tb_agent_run'),
        ('tb_agent_step','run_id','tb_agent_run'),('tb_agent_input_snapshot','run_id','tb_agent_run'),
        ('tb_agent_output','run_id','tb_agent_run'),('tb_skill_version','skill_id','tb_skill'),
        ('tb_skill_file','version_id','tb_skill_version'),('tb_run_skill','run_id','tb_agent_run'),
        ('tb_skill_execution','run_id','tb_agent_run'),
        ('tb_artifact','project_id','tb_project')
    ) AS parents(child,fk,parent) LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',p.child);
        EXECUTE format('CREATE POLICY owned ON %I USING (%I IN (SELECT id FROM %I))',p.child,p.fk,p.parent);
        EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON %I TO mojie_tenant',p.child);
    END LOOP;
END $$;
GRANT SELECT, INSERT ON tb_agent_prompt_snapshot TO mojie_tenant;
ALTER TABLE tb_model_metadata_cache DROP CONSTRAINT tb_model_metadata_cache_pkey;
ALTER TABLE tb_model_metadata_cache ADD PRIMARY KEY(owner_id,provider,base_url,model_id);

CREATE TABLE tb_session (
    token_hash bytea PRIMARY KEY, user_id uuid NOT NULL REFERENCES tb_user(id) ON DELETE CASCADE,
    expires_at timestamptz NOT NULL
);
CREATE INDEX tb_session_expiry ON tb_session(expires_at);
CREATE INDEX tb_session_user ON tb_session(user_id);
CREATE FUNCTION revoke_user_sessions() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM tb_session WHERE user_id = NEW.id;
    RETURN NEW;
END $$;
CREATE TRIGGER revoke_sessions AFTER UPDATE OF password_hash, enabled ON tb_user
    FOR EACH ROW EXECUTE FUNCTION revoke_user_sessions();
