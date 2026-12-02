---
name: team-review
description: Review the current branch against the team's REVIEW.md rules before opening a PR. Use when the user asks to review their branch, check it before a PR, or runs /team-review.
---

# Team review (local)

1. Read `REVIEW.md` at the repository root. Those are the rules.
2. Get the changes: `git fetch origin main` and `git diff origin/main...HEAD`, plus uncommitted changes from `git diff HEAD`.
3. Review only the changed lines, against REVIEW.md plus clear bugs (null handling, wrong status, data loss, security).
4. Report the findings grouped by file, as `path:line`, then **[must]** or **[style]**, then a short fix. List [must] first.
   Group repeats of the same issue in one file.
5. End with the counts, and ask whether to fix the [must] items. Don't change files unless the user says yes.
