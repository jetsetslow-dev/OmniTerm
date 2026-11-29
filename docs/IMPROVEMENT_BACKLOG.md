# Improvement backlog

Improvements found during development but not built yet: over a unit's budget, found after its freeze, bigger than half a unit, or in an area that needs the maintainer's approval. Items found in one week are picked up the following week.

| date | found by | area | what and why (evidence) | size | needs owner? | status |
|---|---|---|---|---|---|---|
| 2026-11-29 | Unit C4 | Host and tunnel editors, Compose builder | The editors' tab row (`EditorTabRow`) and the Compose builder's Form / Raw toggle switch their content at once on a tap. Moving them onto the shared `SubtabRow` and `SubtabPager` would give them the same slide and moving line as every other tab row. They take no swipe, so they were outside the swipe fix (seen while moving the swipeable screens onto the shared component). | S | no | open |
| 2026-11-30 | Unit C4 | Tabs, performance | The first swipe to a page after the app starts composes that page while the finger moves; on the API 35 emulator the app then handled only 2 touch events in 120 ms. Composing the neighbouring page when the app is idle (Pager's prefetch, or composing it once the screen has settled) would take that work off the first swipe. Pages that start work when composed (Files, Monitor) would need checking first. | M | no | open |
