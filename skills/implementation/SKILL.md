# Implementation

Translate an approved architecture-review design into code.

Rules:

- Preserve existing API contracts unless the review explicitly calls for a breaking change.
- Preserve tenant isolation at every layer touched.
- Match the existing package structure and conventions in the module being changed.
- Add or update tests that cover the specific failure modes the architecture review and adversarial review identified — not just the happy path.
- Identify every other component with a dependency on the code being changed before editing (callers, consumers, migrations, config) and note them in the change summary.
- Do not silently expand scope — flag anything that looks like it needs a design decision outside what was approved, rather than deciding it inline.
