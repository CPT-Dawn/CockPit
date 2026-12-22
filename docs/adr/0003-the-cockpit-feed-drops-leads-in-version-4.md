# The cockpit feed drops the Leads in version 4

The factory retired its lead layer on 2026-12-13: the owner's own Claude session now dispatches subagents, and no herdr lead session runs any more. The cockpit feed of version 3 still requires a Leads section (leads running, waiting on the owner and idle), and its Docket counts the ready-for-agent issues a lead holds (`agents.in_progress`) and leaves the PRs a lead holds out of `yours.review`. Each of those counts is now always 0. Version 4 is version 3 without the Leads section, its chip and `agents.in_progress`, and its `yours.review` counts every open PR that is not a draft.

## Considered Options

- **Keep version 3 and send zeros.** Rejected: the CockPit would keep a Leads stack and an "in progress" count that can never move, which reads as idle agents rather than as a part that no longer exists.
- **Make the Leads section optional in version 3.** Rejected: version 3 promises each section exactly once, and Factory pins a copy of the schema. A part removed is a new version (contract/README.md, Versions).

## Consequences

- The app ships first: it reads versions 2, 3 and 4. Factory switches to version 4 once the tablet runs that app, and sends version 3 with its Leads counts at 0 until then.
- In a version 4 feed the Factory panel stacks Queue, Lab and Systems, and the Docket's Agents' side counts the waiting issues alone. Feeds of versions 2 and 3 still show their Leads.
- From 1.0.0 the app reads version 4 alone (#111): the factory has sent it since 2026-12-13, so no older feed reaches the tablet, and one that did would read as no feed.
