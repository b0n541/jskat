# Domain Docs

How the engineering skills should consume this repo's domain documentation when exploring the codebase.

## Before exploring, read these

- `GLOSSARY.md` at the repo root.
- ADRs in `docs/adr/` relevant to the area you're working in.

If either path is absent, proceed silently. The `/domain-modeling` skill creates these files as terms or decisions are resolved through `/grill-with-docs` and `/improve-codebase-architecture`.

## File structure

This repo uses a single domain context.

```
/
├── GLOSSARY.md
└── docs/adr/
```

## Use the glossary's vocabulary

Use the terms defined in `GLOSSARY.md` when naming domain concepts in issues, refactor proposals, hypotheses, and tests. If a term is missing, check how the project already describes the concept and raise any vocabulary gap with `/domain-modeling`.

## Flag ADR conflicts

If a proposal conflicts with an existing ADR, name the ADR and explain why the decision is worth revisiting.
