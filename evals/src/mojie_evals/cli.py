"""Evaluate the writing assistant through an isolated Mojie API."""

import argparse
import os
import sys
from pathlib import Path

import httpx

from .client import API
from .datasets import check_revisions, load_catalog
from .report import compare, review
from .runner import run


def positive(value):
    n = int(value)
    if n < 1:
        raise argparse.ArgumentTypeError("expected a positive integer")
    return n


def main(argv=None, *, transport=None):
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    validate = commands.add_parser("validate", help="Validate all materials offline")
    validate.add_argument(
        "--base", help="Check stable IDs and revisions against a Git commit"
    )
    live = commands.add_parser(
        "run", help="Submit tasks to an isolated backend (may incur charges)"
    )
    live.add_argument("--base-url", default=os.getenv("MOJIE_EVAL_BASE_URL"))
    live.add_argument("--model", default=os.getenv("MOJIE_EVAL_MODEL"))
    live.add_argument(
        "--application-commit", help="Known commit of the deployed backend"
    )
    live.add_argument("--suite")
    live.add_argument("--case")
    live.add_argument("--bad-cases", action="store_true")
    live.add_argument("--repeat", type=positive, default=1)
    live.add_argument(
        "--timeout", type=positive, default=360, help="Observation seconds per turn"
    )
    live.add_argument("--output", type=Path, help="New directory for this run")
    mark = commands.add_parser(
        "review", help="Record a manual judgment and refresh the report"
    )
    mark.add_argument("directory", type=Path)
    mark.add_argument("attempt")
    mark.add_argument("--verdict", required=True, choices=["pass", "fail"])
    mark.add_argument("--note", required=True)
    diff = commands.add_parser(
        "compare", help="Compare runs with matching materials and rules"
    )
    diff.add_argument("left", type=Path)
    diff.add_argument("right", type=Path)
    args = parser.parse_args(argv)
    try:
        if args.command == "compare":
            compare(args.left, args.right)
            return 0
        if args.command == "review":
            review(args.directory, args.attempt, args.verdict, args.note)
            return 0
        catalog = load_catalog()
        if args.command == "validate":
            if args.base:
                check_revisions(catalog, args.base)
            for sample in catalog.samples.values():
                print(
                    sample.case.id,
                    sample.case.revision,
                    sample.case.status,
                    sample.case.name,
                )
            for issue in catalog.incidents.values():
                print(issue.id, issue.status, issue.caseId, issue.name)
            print(f"{len(catalog.samples)} cases, {len(catalog.incidents)} incidents")
            return 0
        selected = catalog.select(args.suite, args.case, args.bad_cases)
        session = os.getenv("MOJIE_SESSION_TOKEN")
        diagnostic = os.getenv("MOJIE_DEV_TRACE_TOKEN")
        if not args.base_url or not args.model:
            parser.error(
                "Set --base-url and --model or MOJIE_EVAL_BASE_URL and MOJIE_EVAL_MODEL"
            )
        if not session or not diagnostic:
            parser.error("Set MOJIE_SESSION_TOKEN and MOJIE_DEV_TRACE_TOKEN")
        url = httpx.URL(args.base_url)
        if (
            url.scheme not in ("http", "https")
            or not url.host
            or url.userinfo
            or url.query
            or url.fragment
        ):
            parser.error(
                "Expected the API base URL without credentials, query or fragment"
            )
        with httpx.Client(
            base_url=url,
            transport=transport,
            timeout=15,
            trust_env=False,
            headers={"Cookie": "mojie_session=" + session, "X-Mojie-Request": "1"},
        ) as http:
            return run(
                API(http, args.model, diagnostic),
                selected,
                args.repeat,
                args.output,
                args.timeout,
                args.application_commit,
            )
    except (ValueError, OSError, httpx.HTTPError, httpx.InvalidURL) as error:
        print(f"Error: {error}", file=sys.stderr)
        return 2
