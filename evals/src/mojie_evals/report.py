import json
from collections import Counter
from datetime import UTC, datetime
from pathlib import Path
from statistics import mean


def now():
    return datetime.now(UTC).isoformat()


def save(path, value):
    temp = path.with_suffix(".tmp")
    temp.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n")
    temp.replace(path)


def load(path):
    return json.loads(path.read_text())


def totals(entries):
    calls = [c for e in entries for t in e["turns"] for c in t.get("calls", [])]
    usage = [c["usage"] or {} for c in calls]
    outcomes = Counter(e["outcome"] for e in entries)
    judgments = Counter(
        e["reviews"][-1]["verdict"] if e["reviews"] else "pending"
        for e in entries
        if e["outcome"] in ("pass", "rule_failure")
    )
    return {
        "attempts": len(entries),
        "outcomes": dict(outcomes),
        "quality": dict(judgments),
        "technicalPasses": outcomes["pass"],
        "meanSeconds": round(mean(e["elapsedSeconds"] for e in entries), 2),
        "modelCalls": len(calls),
        "toolCalls": sum(
            t.get("toolCallCount") or 0 for e in entries for t in e["turns"]
        ),
        "inputTokens": sum(u.get("inputTokens") or 0 for u in usage),
        "outputTokens": sum(u.get("outputTokens") or 0 for u in usage),
        "callsMissingUsage": sum(
            not {"inputTokens", "outputTokens"} <= u.keys() for u in usage
        ),
    }


def summarize(directory: Path):
    entries = [load(path) for path in sorted((directory / "cases").glob("*.json"))]
    by_case, by_suite = {}, {}
    for e in entries:
        by_case.setdefault(e["caseId"], []).append(e)
        by_suite.setdefault(e["suite"], []).append(e)
    manifest = load(directory / "manifest.json")
    grouped = {key: totals(rows) for key, rows in by_case.items()}
    summary = {
        "total": totals(entries),
        "cases": grouped,
        "suites": {k: totals(v) for k, v in by_suite.items()},
    }
    save(directory / "summary.json", summary)
    lines = [
        f"# {manifest['runId']} · {manifest['model']}",
        "",
        "自动检查与人工质量分开统计。人工通过数仅计算已评记录。",
        "",
        "| 样本 | 自动通过/执行 | 人工通过/已评 | 待评 | 平均秒数 | 模型/工具调用 | 输入/输出 Token |",
        "| --- | --- | --- | --- | --- | --- | --- |",
    ]
    for name, stats in [*grouped.items(), ("总计", summary["total"])]:
        quality = Counter(stats["quality"])
        lines.append(
            f"| {name} | {stats['technicalPasses']}/{stats['attempts']} | "
            f"{quality['pass']}/{quality['pass'] + quality['fail']} | {quality['pending']} | "
            f"{stats['meanSeconds']} | {stats['modelCalls']}/{stats['toolCalls']} | "
            f"{stats['inputTokens']}/{stats['outputTokens']} |"
        )
    lines += [
        "",
        "Token 仅统计已返回的用量。缺少完整用量的调用数为 "
        + str(summary["total"]["callsMissingUsage"])
        + "。",
        "",
        "## 逐次记录",
        "",
    ]
    for entry in entries:
        failed = [k for k, ok in entry.get("checks", {}).items() if not ok]
        label = entry["attemptId"]
        issues = ", ".join(entry["badCases"])
        lines.append(
            f"- [{label}](cases/{label}.json) · {entry['outcome']} "
            + ", ".join(failed or [entry.get("error", "")])
            + (f" · {issues}" if issues else "")
        )
    (directory / "report.md").write_text(
        "\n".join(line.rstrip() for line in lines) + "\n"
    )
    return summary


def review(directory, attempt, verdict, note):
    if Path(attempt).name != attempt or not note.strip():
        raise ValueError("Expected an attempt ID and a non-empty review note")
    path = directory / "cases" / f"{attempt}.json"
    entry = load(path)
    if entry["outcome"] not in ("pass", "rule_failure"):
        raise ValueError("No completed answer to review")
    entry["reviews"].append({"at": now(), "verdict": verdict, "note": note})
    save(path, entry)
    summarize(directory)


def compare(left, right):
    a, b = [load(path / "manifest.json") for path in (left, right)]
    if not a.get("finishedAt") or not b.get("finishedAt"):
        raise ValueError("Cannot compare incomplete runs")
    before, after = [load(path / "summary.json")["cases"] for path in (left, right)]
    print(f"{a['runId']} ({a['model']}) -> {b['runId']} ({b['model']})")
    for key in sorted(before.keys() | after.keys()):
        if key not in before or key not in after:
            print(key, "only in one run")
        elif a["graderHash"] != b["graderHash"] or a["cases"][key] != b["cases"][key]:
            print(key, "not comparable: revision, materials or grading changed")
        else:

            def score(row):
                q = Counter(row["quality"])
                return (
                    f"{row['technicalPasses']}/{row['attempts']} auto, "
                    f"{q['pass']}/{q['pass'] + q['fail']} reviewed, {row['meanSeconds']}s"
                )

            print(key, score(before[key]), "->", score(after[key]))
