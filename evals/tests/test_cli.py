import json

import httpx
import pytest

from mojie_evals.cli import main
from mojie_evals.report import load, save


@pytest.fixture(autouse=True)
def config(monkeypatch):
    monkeypatch.setenv("MOJIE_SESSION_TOKEN", "secret-session")
    monkeypatch.setenv("MOJIE_DEV_TRACE_TOKEN", "secret-trace")
    monkeypatch.setenv("MOJIE_EVAL_BASE_URL", "http://localhost/api/v1")
    monkeypatch.setenv("MOJIE_EVAL_MODEL", "test-model")


def response(data):
    return httpx.Response(200, json={"data": data})


class Server:
    def __init__(self):
        self.model = "test-model"
        self.requests = []
        self.outcomes = []
        self.seq = 0

    def __call__(self, request):
        path = request.url.path.removeprefix("/api/v1")
        self.requests.append((request.method, path))
        assert request.headers["Cookie"] == "mojie_session=secret-session"
        assert ("X-Mojie-Diagnostic-Token" in request.headers) == path.endswith(
            "/trace"
        )
        if path == "/health":
            return response({"status": "UP"})
        if path == "/system/capabilities":
            return response({"agentConfigured": True, "modelId": self.model})
        if path == "/projects":
            self.seq = 0
            return response({"id": "p"})
        if path == "/projects/p/conversations":
            return response({"id": "chat"})
        if path == "/conversations/chat":
            return response({"lastSeq": self.seq})
        if path == "/conversations/chat/messages":
            body = json.loads(request.content)
            assert body["expectedConversationSeq"] == self.seq
            self.seq += 2
            return response({"replyJobId": "job"})
        if path == "/conversation-reply-jobs/job":
            self.outcome = self.outcomes.pop(0) if self.outcomes else "SUCCEEDED"
            if self.outcome == "ERROR":
                return httpx.Response(503, text="private details")
            return response(
                {"status": self.outcome, "answer": "林舟怕火", "proposals": []}
            )
        if path.endswith("/trace"):
            assert request.headers["X-Mojie-Diagnostic-Token"] == "secret-trace"
            return response(
                {
                    "modelId": self.model,
                    "promptHash": "hash",
                    "toolSchemaHash": "tools",
                    "modelConfig": {
                        "apiKey": "private details",
                        "apiPath": "/v1/messages",
                    },
                    "errorCode": "MODEL_RATE_LIMITED"
                    if self.outcome == "FAILED"
                    else None,
                    "modelCalls": [
                        {
                            "inputMessageSeqs": [],
                            "status": self.outcome,
                            "usage": {"inputTokens": 4, "outputTokens": 2},
                        }
                    ],
                    "steps": [],
                    "sources": [],
                    "messages": [],
                }
            )
        raise AssertionError(path)


def run(server, directory, *extra):
    return main(
        ["run", "--case", "conversation-001", "--output", str(directory), *extra],
        transport=httpx.MockTransport(server),
    )


def test_wrong_model_stops_before_writes_or_output(tmp_path, capsys):
    server = Server()
    path = tmp_path / "run"
    assert run(server, path, "--model", "wrong") == 2
    assert "Expected model wrong" in capsys.readouterr().err
    assert server.requests == [("GET", "/health"), ("GET", "/system/capabilities")]
    assert not path.exists()


def test_repeat_preserves_failed_attempts_and_excludes_secrets(tmp_path):
    server = Server()
    server.outcomes = ["ERROR", "FAILED"]
    out = tmp_path / "new"
    assert run(server, out, "--repeat", "3") == 1
    summary = load(out / "summary.json")["total"]
    assert summary["outcomes"] == {"harness_error": 1, "job_failure": 1, "pass": 1}
    assert load(out / "cases/conversation-001-003.json")["turns"][-1]["answer"] == "林舟怕火"
    assert summary["inputTokens"] == 16
    assert summary["outputTokens"] == 8
    assert summary["quality"] == {"pending": 1}
    manifest = load(out / "manifest.json")
    assert manifest["applicationCommit"] is None
    assert manifest["promptHashes"] == ["hash"]
    assert manifest["toolSchemaHashes"] == ["tools"]
    assert (
        load(out / "cases/conversation-001-002.json")["error"] == "MODEL_RATE_LIMITED"
    )
    for path in out.rglob("*.json"):
        for private in ("secret-session", "secret-trace", "private details"):
            assert private not in path.read_text()
    assert run(server, out) == 2
    assert server.requests.count(("POST", "/projects")) == 3


def test_human_review_and_comparability(tmp_path, capsys):
    before, after = tmp_path / "a", tmp_path / "b"
    assert run(Server(), before) == run(Server(), after) == 0
    assert (
        main(
            [
                "review",
                str(before),
                "conversation-001-001",
                "--verdict",
                "fail",
                "--note",
                "缺少证据",
            ]
        )
        == 0
    )
    stats = load(before / "summary.json")["total"]
    assert stats["quality"] == {"fail": 1}
    assert stats["technicalPasses"] == 1
    args = ["compare", str(before), str(after)]
    assert main(args) == 0
    assert "0/1 reviewed" in capsys.readouterr().out
    manifest = load(before / "manifest.json")
    manifest["cases"]["conversation-001"]["revision"] = 2
    save(before / "manifest.json", manifest)
    assert main(args) == 0
    assert "not comparable" in capsys.readouterr().out


def test_model_changed_during_execution_aborts_further_submissions(tmp_path):
    server = Server()

    def switched_model(request):
        if request.url.path.endswith("/trace"):
            server.model = "other-model"
        return server(request)

    out = tmp_path / "run"
    assert run(switched_model, out, "--repeat", "2") == 2
    assert server.requests.count(("POST", "/conversations/chat/messages")) == 1
    assert "abortedAt" in load(out / "manifest.json")
    assert load(out / "summary.json")["total"]["outcomes"] == {"configuration_error": 1}
    assert main(["compare", str(out), str(out)]) == 2


def test_observation_timeout_preserves_job_and_continues(tmp_path, monkeypatch):
    from mojie_evals.client import API

    observe = API.observe

    def once(api, job_id, limit):
        monkeypatch.setattr(API, "observe", observe)
        raise TimeoutError

    monkeypatch.setattr(API, "observe", once)
    out = tmp_path / "run"
    assert run(Server(), out, "--repeat", "2") == 1
    entry = load(out / "cases/conversation-001-001.json")
    assert entry["turns"][0]["replyJobId"] == "job"
    assert load(out / "summary.json")["total"]["outcomes"] == {
        "observation_timeout": 1,
        "pass": 1,
    }
