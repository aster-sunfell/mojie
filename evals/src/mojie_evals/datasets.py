import hashlib
import json
from dataclasses import dataclass, field
from pathlib import Path

import yaml

from .schemas import BadCase, Case, Work

ROOT = Path(__file__).resolve().parents[2]


def digest(value) -> str:
    return hashlib.sha256(
        json.dumps(value, sort_keys=True, ensure_ascii=False).encode()
    ).hexdigest()


class UniqueLoader(yaml.SafeLoader):
    def construct_mapping(self, node, deep=False):
        result = super().construct_mapping(node, deep)
        if len(result) != len(node.value):
            raise ValueError(f"Duplicate YAML key near line {node.start_mark.line + 1}")
        return result


def read_yaml(path):
    return yaml.load(path.read_text(), Loader=UniqueLoader)


@dataclass
class Sample:
    suite: str
    case: Case
    work: Work
    rubric: str
    incidents: list[str] = field(default_factory=list)

    @property
    def fingerprint(self):
        # Editorial names, tags and issue status never affect scoring.
        return digest(
            [
                self.case.model_dump(include={"input", "expected", "criteria"}),
                list(self.work.chapters),
                list(self.work.settings),
                self.work.model_dump(),
                self.rubric,
            ]
        )


def load_sample(path, root):
    data = read_yaml(path)
    suite = path.parent.parent
    inputs = data["input"]
    if "target" in inputs and "contentFile" in inputs["target"]:
        target = inputs["target"]
        file = (suite / "fixtures" / target.pop("contentFile")).resolve()
        if (
            not file.is_relative_to((suite / "fixtures").resolve())
            or "content" in target
        ):
            raise ValueError(
                "Expected a single target file inside the suite's fixtures/"
            )
        target["content"] = file.read_text()
    case = Case.model_validate(data)
    if case.id.rsplit("-", 1)[0] != suite.name:
        raise ValueError("Case ID must start with its suite name")
    work = Work()
    if case.input.fixture:
        file = (root / "fixtures" / case.input.fixture).resolve()
        if not file.is_relative_to((root / "fixtures").resolve()):
            raise ValueError("Fixture outside fixtures/")
        work = Work.model_validate(read_yaml(file))
    if case.input.target:
        if "target" in work.chapters:
            raise ValueError("Duplicate target chapter")
        work.chapters["target"] = case.input.target
    resources = work.chapters | work.settings
    if work.chapters.keys() & work.settings.keys():
        raise ValueError("Ambiguous resource name")
    if set(case.expected.fullReads) - resources.keys():
        raise ValueError("Unknown fullReads reference")
    for proposal in case.expected.proposals:
        if proposal.operation == "UPDATE":
            pool = work.chapters if proposal.targetType == "CHAPTER" else work.settings
            source = pool[proposal.target]
            if (
                proposal.replacement
                and source.content.count(proposal.replacement.before) != 1
            ):
                raise ValueError("Replacement must identify exactly one passage")
    rubric = (suite / "rubric.md").read_text().strip()
    if not rubric:
        raise ValueError("Missing manual grading rubric")
    return Sample(suite.name, case, work, rubric)


@dataclass
class Catalog:
    samples: dict[str, Sample]
    incidents: dict[str, BadCase]

    def select(self, suite=None, case=None, bad_cases=False):
        selected = [
            s
            for s in self.samples.values()
            if s.case.status == "active"
            and (not suite or s.suite == suite)
            and (not case or s.case.id == case)
            and (not bad_cases or s.incidents)
        ]
        if not selected:
            raise ValueError("No active case matches the requested filters")
        return selected


def load_catalog(root=ROOT):
    samples, incidents = {}, {}
    for path in sorted((root / "datasets").glob("*/*/*.yaml")):
        folder = path.parent.name
        try:
            if folder == "cases":
                sample = load_sample(path, root)
                if path.stem != sample.case.id or sample.case.id in samples:
                    raise ValueError("Duplicate or mismatched case ID")
                samples[sample.case.id] = sample
            elif folder == "bad-cases":
                issue = BadCase.model_validate(read_yaml(path))
                if path.stem != issue.id or issue.id in incidents:
                    raise ValueError("Duplicate or mismatched incident ID")
                if issue.caseId.rsplit("-", 1)[0] != path.parent.parent.name:
                    raise ValueError("Incident belongs in the referenced suite")
                for ref in issue.evidence:
                    file = (root.parent / ref).resolve()
                    if (
                        not file.is_relative_to(root.parent.resolve())
                        or not file.is_file()
                    ):
                        raise ValueError(f"Missing evidence: {ref}")
                incidents[issue.id] = issue
        except (KeyError, ValueError, TypeError, OSError, yaml.YAMLError) as error:
            raise ValueError(f"{path}: {error}") from error

    def check_links(key, visited):
        if key in visited or key not in samples:
            raise ValueError(f"Unknown or circular replacement: {key}")
        for new_id in samples[key].case.replacedBy:
            check_links(new_id, visited | {key})

    if not samples:
        raise ValueError("Empty catalog")
    for key in samples:
        check_links(key, set())
    for issue in incidents.values():
        sample = samples.get(issue.caseId)
        if not sample or issue.caseRevision > sample.case.revision:
            raise ValueError(f"{issue.id}: unknown case or future revision")
        if issue.status in ("open", "investigating") and sample.case.status != "active":
            raise ValueError(
                f"{issue.id}: link to an active case or retire the incident"
            )
        if issue.status != "obsolete":
            sample.incidents.append(issue.id)
    return Catalog(samples, incidents)


def check_revisions(catalog, base, root=ROOT):
    """Check source-controlled identities without executing code from the base commit."""
    import subprocess

    def git(*args):
        result = subprocess.run(
            ["git", *args], cwd=root, capture_output=True, text=True, check=False
        )
        if result.returncode:
            raise ValueError(f"Cannot read evaluation baseline {base}")
        return result.stdout.strip()

    commit = git("rev-parse", "--verify", "--end-of-options", base + "^{commit}")
    prefix = git("rev-parse", "--show-prefix")
    paths = git("ls-tree", "-r", "--name-only", commit, "--", "datasets").splitlines()
    for name in paths:
        path = Path(name)
        if path.suffix != ".yaml" or path.parent.name not in ("cases", "bad-cases"):
            continue
        if path.parent.name == "bad-cases":
            if path.stem not in catalog.incidents:
                raise ValueError(
                    f"{path.stem}: mark obsolete instead of deleting history"
                )
            continue
        if path.stem not in catalog.samples:
            raise ValueError(f"{path.stem}: retire or supersede the existing ID")
        old = yaml.load(git("show", f"{commit}:{prefix}{name}"), Loader=UniqueLoader)
        current = read_yaml(root / path)
        changed = any(
            current.get(k) != old.get(k) for k in ("input", "expected", "criteria")
        )
        if current["revision"] < old["revision"] + int(changed):
            raise ValueError(
                f"{path.stem}: revision must increase for changed inputs or criteria"
            )
