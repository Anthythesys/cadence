# NOTICE

**Application:** cadence — A resilient YouTube Music playback client with AI-powered next-track ranking.
**Last modified:** 2026-12-02
**License:** GNU General Public License v3.0 (GPL-3.0)

---

## Attributions

### Derived / Inspired By

| Project | Source | License | Role in cadence |
|---|---|---|---|
| **Meld** | [github.com/FrancescoGrazioso/Meld](https://github.com/FrancescoGrazioso/Meld), a fork of [MetrolistGroup/Metrolist](https://github.com/MetrolistGroup/Metrolist) | GPL-3.0 | Architecture inspiration for Media3-based Android playback, stream resolution through `InnerTubeXPlayer`, cache strategy (`StreamUrlCache`, `FormatEntity` persistence). The `ResilientStreamResolver` component mirrors the fix described in this project's bug analysis. Clean-room reimplementation only — no code copied. |
| **spotatui** | [github.com/LargeModGames/spotatui](https://github.com/LargeModGames/spotatui) | see upstream | Design inspiration for configuration UX patterns (DJ features, streaming bitrate selection, theme config) used in `Settings.kt`. No source code incorporated. |
| **ai-dev / tiny_trm** | Private repository `Anthythesys/ai-dev` | Proprietary (research-only) | Algorithmic ideas for the looped transformer block used in `ml/cadence_rec/model.py` and exported to `artifacts/ranker.onnx`. Architecture concepts (SparseLoRA, memory-only recurrence, IterGate) applied; no code was copied across projects. |

### Third-Party Dependencies

| Component | Purpose | License |
|---|---|---|
| Media3 ExoPlayer | Core media playback engine | Apache-2.0 |
| innertubex | YouTube Music stream resolution library | See upstream |
| ONNX Runtime Mobile | Consumes `ranker.onnx` for on-device next-track ranking | MIT |

---

## GPL Compliance Checklist (APK Distribution)

When distributing cadence as an APK, ensure compliance with GPLv3 Section 6 ("Conveying Non-Source Forms"):

- [ ] **Include full GPL-3.0 license text** — present in the project root as `LICENSE`. Distribute verbatim alongside the APK (e.g., included within the APK assets or provided as a downloadable link on the distribution page).
- [ ] **Provide source code** — convey Corresponding Source in one of these ways:
  - Include it bundled with the APK (e.g., as a downloadable zip referenced from an "About" screen); or
  - Provide a written offer valid for ≥ 3 years directing users to the network server where source is hosted at no charge.
- [ ] **Prominent attribution notices** — each copy must conspicuously display:
  - The cadence copyright notice and modification date (2026-12-02);
  - That it is released under GPL-3.0;
  - Attribution to upstream projects (Meld/Metrolist, spotatui, ai-dev/tiny_trm) per the table above.
- [ ] **Mark modifications** — any changes made by this project are dated and noted so downstream users can distinguish them from upstream work.
- [ ] **No additional restrictions** — no technological measures (TCA/DRM) may restrict modification or installation of modified versions on user devices, per GPLv3 Sections 6d and 11.

For full guidance, see <https://www.gnu.org/licenses/gpl-3.0.html>.
