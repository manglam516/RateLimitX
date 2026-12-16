# RateLimitX working instructions

## Documentation standard for every step

Maintain the documentation as both an engineering reference and an SDE-1 interview revision guide. Read README.md and the relevant material in docs/ before changing the project. Preserve earlier explanations, requirements, decisions and historical results. Extend them incrementally. When a decision changes, explain what changed and why, and identify the current guidance.

For each significant technology, engineering concept and architectural decision introduced or changed in a step, cover all of the following across the linked documentation.

1. Define it in plain language.
2. Identify the concrete RateLimitX problem it solves.
3. Explain how it works, including important failure cases.
4. Show where RateLimitX uses it or plans to use it.
5. Explain why it fits the project's requirements and constraints.
6. Identify realistic alternatives.
7. Compare benefits, drawbacks and trade-offs using the same criteria.
8. Include practical code, commands or configuration where relevant. Use safe placeholders for secrets.
9. Include Mermaid diagrams or flowcharts when they clarify relationships, behavior or decisions.
10. Add project-specific interview questions with concise answers that explain the reasoning.

Keep README.md concise. Link to detailed explanations in the blueprint, roadmap and architecture decisions. Reuse existing explanations through links and add missing context where needed. Avoid generic textbook summaries.

Record significant implementation problems with symptoms, impact, evidence, root cause, resolution and verification. If a cause is uncertain or a warning remains unresolved, say so explicitly.

Distinguish implemented functionality, verified results, proposals and future work. State what was tested, under which conditions, and what remains unverified. Keep local checks separate from hosted CI results and performance targets separate from measurements.

During verification, check examples against the project, validate relative links and review Mermaid syntax. Report any verification limitations. Apply this standard to every phase and step, including review and troubleshooting work.
