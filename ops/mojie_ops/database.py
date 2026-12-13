"""PostgreSQL commands and content checks across application schema versions."""

from .common import execute


def sql(container: str, query: str) -> str:
    command = ["docker", "exec", container, "psql", "-U", "mojie", "-d", "mojie", "-At"]
    return execute([*command, "-v", "ON_ERROR_STOP=1", "-c", query]).stdout.decode().strip()


def active_work_query(legacy: bool) -> str:
    counts = [
        "SELECT count(*) FROM tb_skill_upload WHERE status IN ('UPLOADING','VALIDATING')",
    ]
    if legacy:
        counts.append("SELECT count(*) FROM tb_agent_run WHERE status IN ('QUEUED','RUNNING')")
    else:
        counts.extend(
            [
                "SELECT count(*) FROM tb_conversation_reply_job WHERE status IN ('QUEUED','RUNNING','RETRY_WAIT')",
                "SELECT count(*) FROM tb_conversation_title_job WHERE status IN ('QUEUED','RUNNING')",
            ]
        )
    return "SELECT (" + ") + (".join(counts) + ")"


def fingerprint_queries(legacy: bool) -> dict[str, str]:
    # Stable user content columns survive the existing owner-removal migration.
    selections = {
        "projects": "SELECT id,name FROM tb_project ORDER BY id",
        "chapters": "SELECT id,project_id,title,content,version FROM tb_chapter ORDER BY id",
        "revisions": "SELECT id,chapter_id,version,content FROM tb_chapter_revision ORDER BY id",
        "settings": "SELECT id,project_id,title,content FROM tb_setting ORDER BY id",
        "conversations": "SELECT id,project_id,title,last_seq FROM tb_conversation",
        "messages": "SELECT id,conversation_id,seq,role,content FROM tb_conversation_message",
        # Stable export names for the first two snapshot columns on both sides of V20.
        "snapshots": "SELECT id,reply_job_id,hash FROM tb_agent_input_snapshot AS s(id,reply_job_id) ORDER BY id",
    }
    # V18 creates one conversation per standalone run, retaining its original question
    # and any final answer. Hash the exact expected rows alongside existing history.
    if legacy:
        selections["conversations"] += """
                UNION ALL SELECT id, project_id, left(instruction,30), 1 + (analysis IS NOT NULL)::int
                FROM tb_agent_run WHERE conversation_id IS NULL"""
        selections["messages"] += """
                UNION ALL SELECT md5(id::text || ':user')::uuid, id, 1, 'USER', instruction
                FROM tb_agent_run WHERE conversation_id IS NULL
                UNION ALL SELECT md5(id::text || ':assistant')::uuid, id, 2, 'ASSISTANT', analysis
                FROM tb_agent_run WHERE conversation_id IS NULL AND analysis IS NOT NULL"""

    return {
        name: (
            "SELECT count(*) || ':' || encode(sha256(convert_to("
            "COALESCE(string_agg(row_to_json(t)::text, E'\\n' ORDER BY t.id), ''), "
            f"'UTF8')), 'hex') FROM ({query}) t"
        )
        for name, query in selections.items()
    }
