"""Authenticated product API only. Never send session or diagnostic headers to a model."""

import time
import uuid
from contextlib import contextmanager

import httpx

from .schemas import Skill, Work


class PreflightError(ValueError):
    pass


class API:
    def __init__(self, http: httpx.Client, model: str, diagnostic_token: str):
        self.http = http
        self.model = model
        self.diagnostic_token = diagnostic_token

    def request(self, method, path, **kwargs):
        response = self.http.request(method, path, **kwargs)
        response.raise_for_status()
        payload = response.json()
        if not isinstance(payload, dict) or "data" not in payload:
            raise ValueError(f"Unexpected API response for {method} {path}")
        return payload["data"]

    def get(self, path):
        return self.request("GET", path)

    def post(self, path, body=None):
        return self.request("POST", path, json=body)

    def preflight(self):
        health = self.get("/health")
        if not isinstance(health, dict) or health.get("status") != "UP":
            raise PreflightError("Backend is not healthy")
        capabilities = self.get("/system/capabilities")
        if not isinstance(capabilities, dict) or not capabilities.get(
            "agentConfigured"
        ):
            raise PreflightError("Backend has no configured model")
        if capabilities.get("modelId") != self.model:
            raise PreflightError(
                f"Expected model {self.model}, got {capabilities.get('modelId')}"
            )
        return capabilities

    def prepare(self, project_id, work: Work):
        ids = {}
        for name, chapter in work.chapters.items():
            created = self.post(
                f"/projects/{project_id}/chapters", {"title": chapter.title}
            )
            ids[name] = created["id"]
            self.request(
                "PUT",
                f"/chapters/{created['id']}/content",
                json={
                    "content": chapter.content,
                    "expectedVersion": created["version"],
                },
            )
        for name, setting in work.settings.items():
            saved = self.post(f"/projects/{project_id}/settings", setting.model_dump())
            ids[name] = saved["id"]
        return ids

    @contextmanager
    def skill(self, spec: Skill | None):
        if not spec:
            yield None
            return
        name = "eval-" + uuid.uuid4().hex[:12]
        text = f"---\nname: {name}\ndescription: {spec.description}\n---\n{spec.guidance}\n"
        upload = self.request(
            "POST",
            "/skills/import",
            files={"files": ("SKILL.md", text, "text/markdown")},
        )
        if upload["status"] != "READY":
            raise ValueError("Skill import failed")
        key = upload["skillId"]
        path = f"/skills/{key}"
        info = self.get(path)["skill"]
        if info["name"] != name:
            raise ValueError("Unexpected imported skill")
        try:
            self.request(
                "PATCH",
                path,
                json={"expectedVersion": info["version"], "enabled": True},
            )
            yield {"skillId": key, "name": name}
        finally:
            # A discoverable skill changes later prompts, including unrelated suites.
            version = self.get(path)["skill"]["version"]
            self.request("DELETE", path, params={"expectedVersion": version})

    def submit(self, conversation_id, message, mention):
        path = f"/conversations/{conversation_id}"
        boundary = self.get(path)["lastSeq"]
        receipt = self.post(
            path + "/messages",
            {
                "content": message,
                "clientRequestId": str(uuid.uuid4()),
                "expectedConversationSeq": boundary,
                "skillMentions": [mention] if mention else [],
            },
        )
        return receipt["replyJobId"]

    def observe(self, job_id, limit):
        path = f"/conversation-reply-jobs/{job_id}"
        deadline = time.monotonic() + limit
        while True:
            job = self.get(path)
            if job["status"] in {"SUCCEEDED", "FAILED", "CANCELLED"}:
                return job
            if time.monotonic() >= deadline:
                raise TimeoutError("Observation timed out")
            time.sleep(1)

    def trace(self, job_id):
        return self.request(
            "GET",
            f"/conversation-reply-jobs/{job_id}/trace",
            headers={"X-Mojie-Diagnostic-Token": self.diagnostic_token},
        )
