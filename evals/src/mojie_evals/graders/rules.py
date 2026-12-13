from collections import Counter

from ..datasets import Sample


def proposal_checks(sample, ids, proposals):
    expected = sample.case.expected.proposals
    expected_targets = Counter(
        (p.operation, p.targetType, ids.get(p.target)) for p in expected
    )
    actual_targets = Counter(
        (
            p["operation"],
            p["targetType"],
            p.get("targetChapterId") or p.get("targetSettingId"),
        )
        for p in proposals
    )
    checks = {
        "proposalCount": len(expected) == len(proposals),
        "proposalTargets": expected_targets == actual_targets,
        "pendingDrafts": all(
            p["status"] == "PENDING" and p["proposedContent"].strip() for p in proposals
        ),
    }
    resources = sample.work.chapters | sample.work.settings
    for p in expected:
        if p.replacement:
            original = resources[p.target].content
            text = original.replace(p.replacement.before, p.replacement.after)
            checks[f"exactEdit:{p.target}"] = any(
                (item.get("targetChapterId") or item.get("targetSettingId"))
                == ids[p.target]
                and item["proposedContent"] == text
                for item in proposals
            )
    types = Counter(
        (p.operation, ids.get(p.target), p.proposedType)
        for p in expected
        if p.proposedType
    )
    if types:
        checks["settingTypes"] = types <= Counter(
            (p["operation"], p.get("targetSettingId"), p.get("proposedType"))
            for p in proposals
            if p["targetType"] == "SETTING"
        )
    return checks


def grade(sample: Sample, ids, turn, mention):
    expected = sample.case.expected
    checks = proposal_checks(sample, ids, turn["proposals"])
    answer = turn["analysis"] or ""
    checks["hasAnswer"] = bool(answer.strip())
    for name in expected.fullReads:
        kind = "FULL_CHAPTER" if name in sample.work.chapters else "FULL_SETTING"
        checks[f"read:{name}"] = any(
            s["provided"] and s["kind"] == kind and s["resource"] == name
            for s in turn["sources"]
        )
    for tool in dict.fromkeys([*expected.tools, *expected.searchKeywords]):
        keyword = expected.searchKeywords.get(tool)
        checks[f"tool:{tool}"] = any(
            s["tool"] == tool
            and s["status"] == "SUCCEEDED"
            and s["provided"]
            and (keyword is None or s["keyword"] == keyword)
            for s in turn["steps"]
        )
    if mention:
        checks["explicitSkill"] = any(
            s["tool"] == "read_skill"
            and s["skillId"] == mention["skillId"]
            and s["status"] == "SUCCEEDED"
            and s["provided"]
            for s in turn["steps"]
        )
    for text in expected.answerContains:
        checks[f"contains:{text}"] = text in answer
    for text in expected.answerExcludes:
        checks[f"excludes:{text}"] = text not in answer
    return checks
