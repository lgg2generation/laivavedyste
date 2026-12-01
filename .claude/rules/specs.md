---
paths:
  - "openspec/**"
---

- Requirement titles start with a register ID; text uses SHALL/MUST; every scenario has WHEN/THEN that can fail.
- New IDs go in `docs/learn/requirements/register.md` in the same commit.
- Never edit `openspec/changes/archive/`.

- Tools turn `\uXXXX` escapes into literal characters: write escaped special characters into Kotlin/Python sources through a script, then scan the file for raw control, bidi and zero-width characters before committing.
