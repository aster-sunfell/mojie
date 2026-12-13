import shutil

import pytest
import yaml

from mojie_evals.datasets import ROOT, load_catalog, read_yaml


@pytest.fixture
def root(tmp_path):
    folder = tmp_path / "evals"
    shutil.copytree(ROOT / "datasets", folder / "datasets")
    shutil.copytree(ROOT / "fixtures", folder / "fixtures")
    docs = tmp_path / "docs/verification"
    docs.mkdir(parents=True)
    for issue in load_catalog().incidents.values():
        for ref in issue.evidence:
            (tmp_path / ref).touch()
    return folder


def rewrite(path, **updates):
    data = read_yaml(path)
    path.write_text(yaml.safe_dump(data | updates, allow_unicode=True))


def test_original_long_chapter_and_regression_selection():
    catalog = load_catalog()
    long = catalog.select(case="chapter-edit-002")[0]
    assert len(long.work.chapters["target"].content) == 5900
    assert len(catalog.select(suite="content-creation", bad_cases=True)) == 1
    with pytest.raises(ValueError, match="No active case"):
        catalog.select(case="typo")


def test_repaired_issue_still_runs_and_obsolete_drops_out(root):
    file = root / "datasets/chapter-edit/bad-cases/BC-001.yaml"
    issue = read_yaml(file)
    resolution = {
        **issue["discovered"],
        "reason": "修复后复测",
        "passedRuns": 3,
        "verifiedRuns": 3,
    }
    rewrite(file, status="resolved", resolutions=[resolution])
    assert load_catalog(root).select(case=issue["caseId"], bad_cases=True)
    rewrite(file, status="obsolete", reason="本场景已移除")
    with pytest.raises(ValueError, match="No active case"):
        load_catalog(root).select(case=issue["caseId"], bad_cases=True)


def test_invalid_incident_link_and_missing_evidence(root):
    path = root / "datasets/chapter-edit/bad-cases/BC-001.yaml"
    rewrite(path, caseRevision=999)
    with pytest.raises(ValueError, match="future revision"):
        load_catalog(root)
    rewrite(path, caseRevision=1, evidence=["/missing"])
    with pytest.raises(ValueError, match="Missing evidence"):
        load_catalog(root)


def test_retirement_and_circular_replacement(root):
    file = root / "datasets/conversation/cases/conversation-001.yaml"
    rewrite(file, status="deprecated", changeReason="场景退役")
    assert all(s.case.id != file.stem for s in load_catalog(root).select())
    rewrite(file, status="superseded", replacedBy=[file.stem])
    with pytest.raises(ValueError, match="circular"):
        load_catalog(root)


def test_hash_tracks_shared_materials_and_rubric(root):
    def hashes():
        return {k: v.fingerprint for k, v in load_catalog(root).samples.items()}

    prior = hashes()
    fixture = root / "fixtures/river.yaml"
    fixture.write_text(fixture.read_text().replace("只能绕行", "可以绕行"))
    after = hashes()
    assert prior["chapter-edit-001"] != after["chapter-edit-001"]
    assert prior["retrieval-001"] == after["retrieval-001"]
    (root / "datasets/retrieval/rubric.md").write_text("更新核对标准")
    assert hashes()["retrieval-001"] != after["retrieval-001"]


def test_yaml_duplicate_keys_and_unknown_fields_are_errors(root):
    path = root / "datasets/context/cases/context-001.yaml"
    original = path.read_text()
    for field in ("revision", "revison"):
        path.write_text(original + f"{field}: 1\n")
        with pytest.raises(ValueError):
            load_catalog(root)


def test_git_revision_validation(root):
    import subprocess

    from mojie_evals.datasets import check_revisions

    def git(*args):
        subprocess.run(["git", *args], cwd=root.parent, check=True, capture_output=True)

    git("init")
    git("add", "evals")
    git(
        "-c",
        "user.name=Test",
        "-c",
        "user.email=test@example.invalid",
        "commit",
        "-m",
        "baseline",
    )
    path = root / "datasets/context/cases/context-001.yaml"
    rewrite(path, name="标题修订")
    check_revisions(load_catalog(root), "HEAD", root)
    rewrite(path, criteria=["修改评价要求"])
    with pytest.raises(ValueError, match="revision must increase"):
        check_revisions(load_catalog(root), "HEAD", root)
    rewrite(path, revision=2, changeReason="要求更新")
    check_revisions(load_catalog(root), "HEAD", root)
    path.unlink()
    with pytest.raises(ValueError, match="retire"):
        check_revisions(load_catalog(root), "HEAD", root)
