"""Versioned evaluation materials. A case and an incident have independent lifecycles."""

from datetime import date
from typing import Annotated, Literal, Self

from pydantic import BaseModel, ConfigDict, Field, PositiveInt, model_validator

Text = Annotated[str, Field(min_length=1, pattern=r"\S")]
CaseId = Annotated[str, Field(pattern=r"^[a-z][a-z0-9-]*-[0-9]{3,}$")]
SettingType = Literal["CHARACTER", "WORLD", "RULE"]


class Record(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)


class Chapter(Record):
    title: Text
    content: Text


class Setting(Chapter):
    type: SettingType


class Work(Record):
    chapters: dict[Text, Chapter] = {}
    settings: dict[Text, Setting] = {}


class Skill(Record):
    description: Text
    guidance: Text


class Input(Record):
    fixture: Text | None = None
    target: Chapter | None = None
    skill: Skill | None = None
    turns: list[Text] = []
    message: Text


class Replacement(Record):
    before: Text
    after: Text


class Proposal(Record):
    operation: Literal["CREATE", "UPDATE"]
    targetType: Literal["CHAPTER", "SETTING"]
    target: Text | None = None
    proposedType: SettingType | None = None
    replacement: Replacement | None = None

    @model_validator(mode="after")
    def check_target(self) -> Self:
        if (self.operation == "UPDATE") != bool(self.target):
            raise ValueError("Only UPDATE needs a target")
        if self.replacement and not self.target:
            raise ValueError("Replacement requires an existing target")
        if self.proposedType and self.targetType != "SETTING":
            raise ValueError("Only settings have proposedType")
        return self


class Expected(Record):
    proposals: list[Proposal]
    fullReads: list[Text] = []
    tools: list[Text] = []
    searchKeywords: dict[Literal["search_chapters", "search_settings"], Text] = {}
    answerContains: list[Text] = []
    answerExcludes: list[Text] = []
    evidence: list[Text] = []
    conclusion: Text


class Case(Record):
    id: CaseId
    revision: PositiveInt
    name: Text
    status: Literal["draft", "active", "deprecated", "superseded"]
    tags: list[Text] = []
    changeReason: Text | None = None
    replacedBy: list[CaseId] = []
    input: Input
    expected: Expected
    criteria: list[Text] = Field(min_length=1)

    @model_validator(mode="after")
    def check_version(self) -> Self:
        if (
            self.revision > 1 or self.status in ("deprecated", "superseded")
        ) and not self.changeReason:
            raise ValueError("Revised or retired cases need changeReason")
        if (self.status == "superseded") != bool(self.replacedBy):
            raise ValueError("Only superseded cases must link to replacements")
        if bool(self.input.skill) != ("{skill}" in self.input.message):
            raise ValueError("An explicit skill requires {skill} in the final message")
        return self


class Discovery(Record):
    date: date
    model: Text
    commit: Text | None = None


class Resolution(Discovery):
    commit: Text
    verifiedRuns: PositiveInt
    passedRuns: int = Field(ge=0)
    reason: Text

    @model_validator(mode="after")
    def check_runs(self) -> Self:
        if self.passedRuns > self.verifiedRuns:
            raise ValueError("passedRuns exceeds verifiedRuns")
        return self


class BadCase(Record):
    id: Annotated[str, Field(pattern=r"^BC-[0-9]{3,}$")]
    name: Text
    status: Literal["open", "investigating", "resolved", "accepted", "obsolete"]
    severity: Literal["low", "medium", "high"]
    caseId: CaseId
    caseRevision: PositiveInt
    discovered: Discovery
    actual: Text
    expected: Text
    evidence: list[Text] = Field(min_length=1)
    resolutions: list[Resolution] = []
    reason: Text | None = None

    @model_validator(mode="after")
    def check_status(self) -> Self:
        if self.status == "resolved" and not self.resolutions:
            raise ValueError("Resolved incidents need verification history")
        if self.status in ("accepted", "obsolete") and not self.reason:
            raise ValueError("Document why this incident was accepted or retired")
        return self
