import os
import subprocess
import tempfile
import unittest
import uuid
from unittest.mock import patch

from mojie_ops.common import ROOT
from mojie_ops.docker import DockerDriver


@unittest.skipUnless(
    os.getenv("MOJIE_TEST_POSTGRES_CONTAINER"), "requires a disposable PostgreSQL 18 container"
)
class ReplyJobUpgradeTest(unittest.TestCase):
    def test_v17_backup_migrates_without_losing_history(self):
        docker = ["docker", "exec", "-i", os.environ["MOJIE_TEST_POSTGRES_CONTAINER"]]

        def database():
            name = "mojie_upgrade_" + uuid.uuid4().hex
            subprocess.run([*docker, "createdb", "-U", "mojie", name], check=True)
            self.addCleanup(subprocess.run, [*docker, "dropdb", "-U", "mojie", name], check=True)
            return {"database": name, "port": 18088}

        def sql(record, query):
            return subprocess.check_output(
                [
                    *docker,
                    "psql",
                    "-XqAt",
                    "-U",
                    "mojie",
                    "-d",
                    record["database"],
                    "--single-transaction",
                    "-v",
                    "ON_ERROR_STOP=1",
                    "-f",
                    "-",
                ],
                input=query,
                text=True,
            ).strip()

        def migrate(record, versions):
            directory = ROOT / "backend/src/main/resources/db/migration"
            for version in versions:
                (path,) = directory.glob(f"V{version}__*.sql")
                sql(record, path.read_text())

        old, candidate = database(), database()
        migrate(old, range(1, 18))
        sql(
            old,
            """
            INSERT INTO tb_project(name) VALUES ('旧作品');
            INSERT INTO tb_conversation(project_id,title,model_id,model_config)
                SELECT id,'已有对话','model','{}' FROM tb_project;
            INSERT INTO tb_agent_prompt_snapshot(hash,kind,content)
                VALUES (repeat('a',64),'SYSTEM_PROMPT','prompt'),(repeat('b',64),'TOOL_SCHEMA','tools');
            INSERT INTO tb_agent_run(project_id,task_type,instruction,analysis,client_request_id,request_digest,
                status,deadline_at,finished_at,model_id,prompt_hash,tool_schema_hash,config_snapshot)
                SELECT p.id,'ASSISTANT',r.question,r.answer,uuidv7(),repeat('c',64),r.status,now(),
                       CASE WHEN r.status='SUCCEEDED' THEN now() END,'model',repeat('a',64),repeat('b',64),'{}'
                FROM tb_project p CROSS JOIN (VALUES ('问题一','原始回答','SUCCEEDED'),('问题二',NULL,'QUEUED'))
                    AS r(question,answer,status);
            INSERT INTO tb_agent_model_call(run_id,call_index,input_message_seqs,status,finished_at)
                SELECT id,1,'{}','SUCCEEDED',now() FROM tb_agent_run WHERE status='SUCCEEDED';
            INSERT INTO tb_agent_event(run_id,seq,type,payload)
                SELECT r.id,e.seq,e.kind,'{}' FROM tb_agent_run r
                CROSS JOIN (VALUES (1,'script.started'),(2,'script.finished'),(3,'artifact.created'),(4,'skill.loaded')) e(seq,kind)
                WHERE r.status='SUCCEEDED';
            INSERT INTO tb_agent_input_snapshot(run_id,call_index,hash,request)
                SELECT run_id,1,repeat('d',64),'{}' FROM tb_agent_model_call;
        """,
        )
        driver = DockerDriver({"root": ".", "drainTimeoutSeconds": 0})
        with (
            patch.object(driver, "sql", side_effect=sql),
            patch(
                "mojie_ops.docker.http_json",
                return_value={"data": {"active": True, "activeWrites": 0}},
            ),
        ):
            with self.assertRaisesRegex(RuntimeError, "Drain timed out"):
                driver.drain(old)
            sql(
                old,
                "UPDATE tb_agent_run SET status='CANCELLED',finished_at=now() WHERE status='QUEUED'",
            )
            driver.drain(old)
            expected = driver.fingerprint(old)
            with tempfile.TemporaryFile() as dump:
                subprocess.run(
                    [*docker, "pg_dump", "-U", "mojie", "-Fc", old["database"]],
                    stdout=dump,
                    check=True,
                )
                dump.seek(0)
                subprocess.run(
                    [
                        *docker,
                        "pg_restore",
                        "-U",
                        "mojie",
                        "-d",
                        candidate["database"],
                        "--exit-on-error",
                        "--single-transaction",
                    ],
                    stdin=dump,
                    check=True,
                )
            migrate(candidate, range(18, 24))
            self.assertEqual(
                "4:skill.loaded",
                sql(
                    candidate,
                    "SELECT seq || ':' || type FROM tb_agent_event WHERE seq BETWEEN 1 AND 4 AND type "
                    "IN ('script.started','script.finished','artifact.created','skill.loaded')",
                ),
            )
            driver.drain(candidate)
            self.assertEqual("3", sql(candidate, "SELECT count(*) FROM tb_conversation"))
            self.assertEqual("3", sql(candidate, "SELECT count(*) FROM tb_conversation_message"))
            self.assertEqual(expected, driver.fingerprint(candidate))
            sql(
                candidate,
                "UPDATE tb_conversation_message SET content='正文改变' WHERE role='ASSISTANT'",
            )
            self.assertNotEqual(expected["messages"], driver.fingerprint(candidate)["messages"])
            self.assertEqual(expected, driver.fingerprint(old))
