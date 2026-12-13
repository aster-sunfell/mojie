RELEASE = {
    "schemaVersion": 1,
    "deploymentContract": 4,
    "repository": "owner/mojie",
    "sourceRef": "refs/heads/main",
    "commit": "a" * 40,
    "runId": 42,
    "runNumber": 2,
    "runAttempt": 1,
    "images": {
        name: f"ghcr.io/owner/mojie-{name}@sha256:" + "b" * 64 for name in ("backend", "web")
    },
}
