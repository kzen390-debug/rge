# RGE Security Threat Model & Privacy Design

## Trust Boundaries
All imported `.rge` archives, `.rhai` scripts, asset binaries, and LLM responses/tool calls are treated as **untrusted input**. Security boundaries are enforced in compiled Rust and Kotlin code—never via LLM prompt instructions alone.

## Primary Mitigations
- **Archive Safety:** ZIP slip path canonicalization, streaming 250 MB decompression cap, 100:1 ratio cap, duplicate entry rejection, SHA-256 verification.
- **Script Sandboxing:** Strict Rhai operation, recursion, string, array, map, and module limits; zero OS/network/FS bindings.
- **Prompt Injection Defense:** Mode-enforced tool registry, staged-only edits, mandatory explicit confirmation for destructive actions.
- **Privacy & Offline Guarantee:** Full game engine runs 100% offline. Cloud AI requires explicit privacy consent before first send; API keys and chat logs are excluded from `.rge` exports.
