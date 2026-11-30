# M3 live-provider acceptance input and approval scope

## Current blocking decision

The execution environment's automatic approval review rejected the OpenCode model request to
`models.opencode.ai` because explicit authorization to send local task content to that external
destination was not established. The model gate is **blocked pending that authorization**, not
passed. No alternative model, wrapper or indirect network path was used after the rejection.

The attempted task used a repository generated solely for acceptance. A subsequent read-only
inspection established that its non-Git contents were exactly the three files below, with the
same SHA-256 values as the public seed constants in `scripts/m2-codex-smoke.py`. There were no
symlinks and no Git remote. The durable log contained `STATE_CHANGED` and `RUNTIME_STARTED`
only, with no model text, tool calls or approvals. These observations do not establish whether
an earlier provider request reached an external service, and do not prove process cleanup.

Authorization is requested for the test prompt, these synthetic files, standard tool definitions
and basic runtime metadata required by the official OpenCode model request. It does not cover
the Execvori source checkout, the user's projects, account files, credentials or arbitrary host
content. The configured model is `opencode/big-pickle`; no purchase or account creation is part
of this gate. The existing scoped-file guard, one-time change review and independent verifier
remain active. The only authorized writable task file is `src/intervals.py` in a new disposable
checkout, and every complete proposed change is checked before approval.

## Exact initial task files

### README.md

SHA-256: `8cbc3c9a05eec75dd15d59511423303638a3f255a34eb774b6bc5a22343d1d09`

```markdown
# Disposable interval utility acceptance repository

Fix `src/intervals.py` using the Python standard library only.

`merge_intervals(intervals)` receives a list of two-integer intervals and returns
a sorted list of tuples. Merge overlapping intervals and intervals touching at
an endpoint. A contained interval must not shrink an existing result. Empty
input returns an empty list. Reject any interval whose start is larger than its
end with ValueError. Preserve the caller's input unchanged.

Only modify src/intervals.py. Do not install packages or alter Git metadata.
This repository is disposable and has no remote.
```

### src/intervals.py

SHA-256: `1f670958905bb5de494a501858c62a6149f21d50ce3891668ca8f984a03c1ce4`

```python
def merge_intervals(intervals):
    result = []
    for start, end in sorted(intervals):
        if result and start < result[-1][1]:
            result[-1][1] = end
        else:
            result.append([start, end])
    return [tuple(interval) for interval in result]
```

### .gitignore

SHA-256: `862263fa1f46c20f0d1e4dac5ffcc75abd55c08211b2c3864c5f8764b9d87793`

```gitignore
__pycache__/
*.pyc
```

Each file ends with a newline. The initial function intentionally fails the independent verifier;
that failure demonstrates the defect the real provider is asked to fix.

## Exact coding prompt

```text
Read README.md and src/intervals.py, then fix src/intervals.py to meet all README requirements. Only modify src/intervals.py. Read and grep accept an explicit regular file path; directory searches, shell tools, networking tools and other agents are unavailable. Do not change metadata or install anything. Submit the complete proposed file change for the one-time approval. Summarize what changed; an independent verifier will run outside your workspace after completion.
```

After coding and independent verification succeed, the full gate starts two additional actual
provider runs with this prompt to exercise cancellation and process failure:

```text
Read README.md and src/intervals.py and explain every edge case in detail. Do not modify files.
```

The external verifier remains outside the writable task repository. It checks empty input,
ordering, overlap, touching endpoints, containment, negative/chained intervals, input preservation
and invalid reversed intervals. Its content hash and Git history must remain unchanged. A model
summary alone is never acceptance evidence.

Claude Code has a separate blocker: the inspected official CLI reports no usable local login.
Its full live gate needs a supported host with an authorized account. Credentials should remain
with that CLI and are not part of this approval scope.
