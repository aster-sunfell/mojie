import pytest

from mojie_evals.datasets import load_catalog
from mojie_evals.graders.rules import grade, proposal_checks
from mojie_evals.graders.trace import evidence


@pytest.fixture(scope="module")
def samples():
    return load_catalog().samples


def test_create_requires_all_three_and_no_extras(samples):
    sample = samples["content-creation-001"]
    drafts = [
        {
            "operation": "CREATE",
            "targetType": "SETTING",
            "proposedType": kind,
            "status": "PENDING",
            "proposedContent": "草稿",
        }
        for kind in ("RULE", "RULE", "WORLD", "CHARACTER")
    ]
    for n in (2, 3, 4):
        assert all(proposal_checks(sample, {}, drafts[:n]).values()) == (n == 3)
    assert not all(proposal_checks(sample, {}, drafts[1:]).values())


def test_long_exact_edit_detects_truncation_and_wrong_target(samples):
    sample = samples["chapter-edit-002"]
    content = sample.work.chapters["target"].content.replace(
        "林舟游到了对岸。", "林舟沿桥走到了对岸。"
    )
    draft = {
        "operation": "UPDATE",
        "targetType": "CHAPTER",
        "targetChapterId": "c",
        "status": "PENDING",
        "proposedContent": content,
    }

    def passes(item):
        return all(proposal_checks(sample, {"target": "c"}, [item]).values())

    assert passes(draft)
    assert not passes(dict(draft, proposedContent=content[:-1]))
    assert not passes(dict(draft, targetChapterId="other"))
    assert not passes(dict(draft, status="APPLIED"))


def test_full_chapter_must_reach_successful_request_and_no_internal_fields(samples):
    sample = samples["consistency-002"]
    trace = {
        "modelCalls": [
            {"status": "FAILED", "inputMessageSeqs": [3]},
            {"status": "SUCCEEDED", "inputMessageSeqs": [2]},
        ],
        "sources": [
            {"toolExecutionId": "read", "chapterId": "c", "kind": "FULL_CHAPTER"}
        ],
        "messages": [{"messageSeq": 3, "toolExecutionId": "read"}],
        "steps": [],
    }

    def checks(answer):
        turn = dict(evidence(trace, {"target": "c"}), proposals=[], analysis=answer)
        return grade(sample, {}, turn, None)

    assert not checks("没有证据")["read:target"]
    trace["modelCalls"][1]["inputMessageSeqs"].append(3)
    assert all(checks("没有证据").values())
    assert not all(checks("finalResponseRequired").values())


def test_search_requires_the_requested_keyword(samples):
    trace = {
        "modelCalls": [{"status": "SUCCEEDED", "inputMessageSeqs": [1]}],
        "messages": [{"messageSeq": 1, "toolExecutionId": "search"}],
        "sources": [],
        "steps": [
            {
                "toolExecutionId": "search",
                "toolName": "search_chapters",
                "status": "SUCCEEDED",
                "args": {"keyword": "泅水"},
            }
        ],
    }

    def searched():
        turn = dict(evidence(trace, {}), proposals=[], analysis="没有命中")
        return grade(samples["retrieval-001"], {}, turn, None)["tool:search_chapters"]

    assert not searched()
    trace["steps"][0]["args"]["keyword"] = "游泳"
    assert searched()
