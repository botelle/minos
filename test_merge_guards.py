"""Guards against the merge-train update loop (2026-08-18).

Symptom: every merge onto `main` re-updated every open PR; each update wrote a new
head commit; `dismiss_stale_approvals` then wiped the approvals the PR already had,
so it went from "needs a review" to "needs a review AND a CI run" — and the next
merge did it again. On these repos `block_on_outdated_branch` is false, so the
update was never required in the first place.
"""
import asyncio
import os

# app.py reads its config at import time; these are never used by the pure guards
# under test (no network call is made — the client is stubbed).
os.environ.setdefault("FORGEJO_TOKEN", "test")
os.environ.setdefault("FORGEJO_URL", "http://127.0.0.1:3001")
os.environ.setdefault("REPOS", "botelle/sniff")
os.environ.setdefault("WEBHOOK_SECRET", "test")
os.environ.setdefault("MINOS_USERS", "test:test")

import app


def test_update_would_hurt_when_stale_dismissal_and_no_outdated_block():
    rule = {"dismiss_stale_approvals": True, "block_on_outdated_branch": False}
    assert "dismiss approvals" in app.update_would_hurt(rule)


def test_update_would_hurt_when_base_does_not_require_up_to_date():
    assert app.update_would_hurt({"block_on_outdated_branch": False}) != ""


def test_update_is_fine_when_base_requires_up_to_date():
    assert app.update_would_hurt({"block_on_outdated_branch": True,
                                  "dismiss_stale_approvals": True}) == ""


def test_no_rule_means_no_opinion():
    assert app.update_would_hurt({}) == ""


class _Resp:
    def __init__(self, payload, code=200): self._p, self.status_code = payload, code
    def json(self): return self._p


class _Client:
    """Minimal stand-in: protection rule then reviews."""
    def __init__(self, rule, reviews): self.rule, self.reviews = rule, reviews
    async def get(self, url, headers=None, params=None):
        return _Resp(self.rule) if "branch_protections" in url else _Resp(self.reviews)


def _gap(rule, reviews):
    app._protection_cache.clear()
    pr = {"base": {"ref": "main"}}
    return asyncio.run(app.approval_gap(_Client(rule, reviews), "botelle/sniff", 1, pr))


RULE = {"required_approvals": 2, "enable_approvals_whitelist": True,
        "approvals_whitelist_username": ["rhadamanthus", "botelle"]}


def test_one_approval_of_two_names_the_missing_reviewer():
    gap = _gap(RULE, [{"user": {"login": "botelle"}, "state": "APPROVED"}])
    assert "needs 2 approvals (has 1)" in gap and "rhadamanthus" in gap


def test_duplicate_approvals_from_one_user_count_once():
    gap = _gap(RULE, [{"user": {"login": "botelle"}, "state": "APPROVED"}] * 3)
    assert "has 1" in gap


def test_stale_approvals_do_not_count():
    gap = _gap(RULE, [{"user": {"login": "rhadamanthus"}, "state": "APPROVED", "stale": True},
                      {"user": {"login": "botelle"}, "state": "APPROVED"}])
    assert "has 1" in gap


def test_off_whitelist_approval_does_not_count():
    gap = _gap(RULE, [{"user": {"login": "botelle"}, "state": "APPROVED"},
                      {"user": {"login": "stranger"}, "state": "APPROVED"}])
    assert "has 1" in gap


def test_both_required_approvals_clear_the_gate():
    assert _gap(RULE, [{"user": {"login": "botelle"}, "state": "APPROVED"},
                       {"user": {"login": "rhadamanthus"}, "state": "APPROVED"}]) == ""


def test_changes_requested_wins_over_count():
    assert _gap(RULE, [{"user": {"login": "botelle"}, "state": "APPROVED"},
                       {"user": {"login": "rhadamanthus"}, "state": "APPROVED"},
                       {"user": {"login": "rhadamanthus"}, "state": "REQUEST_CHANGES"}]) == "changes requested"


def test_unreadable_reviews_never_block():
    class Boom(_Client):
        async def get(self, url, headers=None, params=None):
            if "branch_protections" in url: return _Resp(RULE)
            raise RuntimeError("forgejo down")
    app._protection_cache.clear()
    assert asyncio.run(app.approval_gap(Boom(RULE, []), "botelle/sniff", 1, {"base": {"ref": "main"}})) == ""
