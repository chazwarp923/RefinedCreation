# Performance benchmarks

Benchmarks of Refined Creation's hot paths on a large Refined Storage network, run with:

```
./gradlew runBenchmarks
```

They are left out of `runGameTestServer`. Results are written to `build/benchmarks/latest.md`; add `-Pprofile`
to also record a JFR profile to `build/benchmarks/benchmarks.jfr`.

## Test network

- 10,001 item types: every registry item, enchanted books, potions, damaged tools and named variants, with counts
  from 1 to 100,000
- 32 storage blocks (28 × 64k, 4 creative) and a creative controller
- 34 Autocrafters holding about 300 processing patterns
- A Logistics Bridge with its Packager and Stock Link, a Logistics Dispatcher, and a Logistics Workbench

## Results

Measured on 2026-11-25. Three builds were run back to back, twice each, and each figure is the mean of the two
runs' medians:

- **Baseline:** `ac534fb`, before the optimization pass
- **main:** `0b684f2`, after the optimizations in Refined Creation's own code
- **Mixin branch:** main plus the mixin fast paths into Create, as later committed in "Add mixin fast paths into
  Create for large bridge networks"

Times vary by up to about 1.5× between runs on the test machine, so treat changes under about 1.2× as noise.

This table was measured with fixed warm-up and iteration counts, which ended the sub-millisecond benchmarks
before the JIT had finished compiling them. Their figures here (B5, B6, B7a, B7b, W6b and D1) are 2–4× higher
than with the time-based warm-up the suite now uses, which runs each phase for at least 200 ms. They still compare
fairly with each other, since every build was measured the same way, but not with newer runs.
Allocations are bytes per operation from the first run of each build. A dash means the benchmark didn't exist in
that build. The baseline's W6a rebuilt the list from scratch, so it compares with both W6a and W6a1.

B8 and B8b then targeted whichever item sat in the middle slot, and RS's slot order changes from run to run.
Create's `ItemHelper.extract` keeps scanning until it has 64 items, so when that item couldn't fill 64 from its own
slot the scan ran to the last slot and took about twice as long. The runs in this table all stopped partway (their
allocations match), but on different items at different positions, so the B8 rows are approximate. B8 now picks
the first item from the middle that can fill 64, and B8c measures the full scan.

| ID | Operation | Baseline | main | vs baseline | Mixin branch | vs main | Alloc baseline → main → mixin |
|---|---|---:|---:|---:|---:|---:|---|
| N0 | Server tick, large network idle | 382 µs | 352 µs | ~ | 348 µs | ~ | n/a → n/a → n/a |
| B1 | Packager stock summary rebuild after a network change | 5.85 ms | 4.68 ms | 1.3× faster | 2.02 ms | 2.3× faster | 5.3 MB → 3.9 MB → 1022.4 KB |
| B2a | Network summary (accurate), Packager summary cached | 2.35 ms | 2.50 ms | ~ | 647 µs | 3.9× faster | 3.5 MB → 3.5 MB → 576.4 KB |
| B2b | Network summary (accurate) after a network change | 9.27 ms | 8.43 ms | ~ | 2.92 ms | 2.9× faster | 12.3 MB → 7.9 MB → 1.9 MB |
| B3 | Package a 2,000-item order of one item | 15.29 ms | 8.63 ms | 1.8× faster | 6.05 ms | 1.4× faster | 20.0 MB → 4.0 MB → 1.1 MB |
| B4 | Package a 20-item-type order (100 of each) | 24.25 ms | 12.39 ms | 2.0× faster | 8.40 ms | 1.5× faster | 27.6 MB → 4.1 MB → 1.1 MB |
| B5 | Unpack a 9-stack package into the network | 38 µs | 40 µs | ~ | 39 µs | ~ | 7.7 KB → 7.7 KB → 7.7 KB |
| B6 | 20 bridge crafting ticks (one craftables refresh) | 36 µs | 41 µs | 1.1× slower | 42 µs | ~ | 14.2 KB → 14.3 KB → 14.2 KB |
| B7a | Bridge server tick, network unchanged | 0.4 µs | 0.5 µs | 1.2× slower | 0.5 µs | 1.1× faster | 762 B → 762 B → 762 B |
| B7b | Bridge server tick, network changed | 0.4 µs | 0.4 µs | ~ | 0.5 µs | 1.1× slower | 762 B → 762 B → 762 B |
| B8 | Filtered funnel extract (simulated), item in the middle of 10001 slots | 7.42 ms | 6.34 ms | 1.2× faster | 1.74 ms | 3.6× faster | 1.6 MB → 273.8 KB → 391.0 KB |
| B8b | Filtered funnel extract (simulated) after a network change | 7.05 ms | 5.79 ms | 1.2× faster | 811 µs | 7.1× faster | 1.9 MB → 273.8 KB → 391.0 KB |
| W1 | Stock sync check, stock unchanged | 2.25 ms | 234 µs | 9.6× faster | 222 µs | ~ | 3.4 MB → 250.4 KB → 251.4 KB |
| W1b | Stock sync check, summary rebuilt but stock unchanged | - | 441 µs |  | 388 µs | 1.1× faster | - → 250.4 KB → 251.4 KB |
| W2 | Stock sync send: copy + encode 10001 entries | 6.77 ms | 6.04 ms | 1.1× faster | 5.49 ms | 1.1× faster | 8.8 MB → 5.2 MB → 5.2 MB |
| W2c | Stock sync send, counts only: compare + encode | - | 1.23 ms |  | 1.07 ms | 1.1× faster | - → 704.7 KB → 706.7 KB |
| W2b | Stock packet decode (client) | 2.84 ms | 3.01 ms | ~ | 3.02 ms | ~ | 6.6 MB → 6.6 MB → 6.7 MB |
| W3 | Order 64 diamonds from the stock list | 9.33 ms | 6.77 ms | 1.4× faster | 2.46 ms | 2.7× faster | 12.3 MB → 7.9 MB → 1.9 MB |
| W4 | Order ingredients for 64 crafts of a 9-ingredient pattern | 12.62 ms | 7.19 ms | 1.8× faster | 2.64 ms | 2.7× faster | 15.4 MB → 7.9 MB → 2.0 MB |
| W5 | Recipe transfer for 8 crafts, all 9 ingredients from the network | 14.23 ms | 6.58 ms | 2.2× faster | 1.97 ms | 3.3× faster | 15.4 MB → 7.9 MB → 2.0 MB |
| W6a | Client stock list: stock update (names + sort) | 11.48 ms | 3.64 ms | 3.2× faster | 3.58 ms | ~ | 4.9 MB → 873.0 KB → 873.0 KB |
| W6a1 | Client stock list: first stock after opening (names + sort) | - | 5.89 ms |  | 6.00 ms | ~ | - → 5.1 MB → 5.1 MB |
| W6a2 | Client stock list: counts update (apply + sort by count) | - | 1.86 ms |  | 1.89 ms | ~ | - → 575.6 KB → 575.7 KB |
| W6b | Client stock list: one keystroke in the search box | 310 µs | 358 µs | 1.2× slower | 336 µs | ~ | 75.3 KB → 75.3 KB → 75.3 KB |
| W6c | Client stock list: change sort | 3.35 ms | 3.64 ms | ~ | 3.37 ms | ~ | 80.3 KB → 158.4 KB → 158.4 KB |
| D1 | Dispatcher step: simulate + execute, 9 ingredients | 24 µs | 19 µs | 1.2× faster | 17 µs | ~ | 5.0 KB → 5.0 KB → 5.0 KB |
| D2 | Start an RS task for 64 crafts through the dispatcher | 838 µs | 831 µs | ~ | 816 µs | ~ | 1.3 MB → 1.3 MB → 1.3 MB |
| D3 | Server tick while RS dispatches a 64-craft task | 280 µs | 320 µs | 1.1× slower | 320 µs | ~ | n/a → n/a → n/a |

### Added later

Measured on 2026-12-02 on main with the mixins (`d9fcea6`) and the time-based warm-up, the mean of two runs'
medians. These compare with each other, not with the table above. Allocations show both runs where they differed
(see below).

| ID | Operation | main + mixins | Alloc |
|---|---|---:|---|
| B8 | Filtered funnel extract (simulated), item in the middle of 10001 slots | 350 µs | 353 KB |
| B8b | Filtered funnel extract (simulated) after a network change | 349 µs | 237 / 353 KB |
| B8c | Filtered funnel extract (simulated), unstackable item: scans all 10001 slots | 714 µs | 473 / 708 KB |

Since `d9fcea6` the funnel filter tests the bridge's cached stack instead of a copy when the slot holds no more
than the amount asked for, which cut these allocations by about 10%. Times were within noise of the earlier runs
(B8 367–519 µs, B8c 740–826 µs).

A funnel filtered on an unstackable item (a tool, potion or enchanted book), or on an item the network holds
fewer than 64 of, always scans every slot, as in B8c.

The B8 allocation figures vary by about 1.5× between runs, though every run scans the same slots: they depend on
how much of the mixin path's per-slot allocation the JIT's escape analysis removes in that run's compile. Before
`d9fcea6` that was either 56 or 80 bytes per scanned slot, and 152 bytes every time with escape analysis off; it is
now about 49 or 72 bytes. Times are barely affected.

### Workbench stock sync by delta (network protocol 3)

The workbench used to resend its whole stock list whenever an item type came or went, and every count when only
counts changed. It now sends a delta against the list the client holds: the entries removed, the counts changed
and the new entries. The whole list is still sent when the screen opens, when the workbench is retuned, and when
the client finds a delta doesn't fit what it holds.

Measured on 2026-12-03, the mean of two runs' medians. "Before" is the protocol 2 behaviour measured the same
day: a full resend, or for W2c the counts packet.

| ID | Stock change | Before (server) | Delta (server) | Before (client) | Delta (client) | Packet before → delta |
|---|---|---:|---:|---:|---:|---|
| W1 | None (nothing is sent) | 220 µs | 220 µs | | | |
| W2c | One count in ten | 615 µs | 382 µs | | | 18 KB → 2.6 KB |
| W2d1 | One item type added | 2.28 ms | 411 µs | 2.15 ms | 34 µs | 156 KB → 20 B |
| W2d2 | One item type removed | 2.19 ms | 427 µs | 2.15 ms | 35 µs | 156 KB → 6 B |
| W2d3 | 10 types added, 10 removed, one count in ten | 2.33 ms | 446 µs | 2.15 ms | 56 µs | 156 KB → 2.8 KB |

The client figure before is decoding the whole list (W2b). Applying a delta keeps the client's unchanged entries
as the same objects, so the stock list on screen updates as cheaply as after a counts packet (W6a2, 1.39 ms with
a re-sort by count).

The server matches entries by walking the old and new lists together, looking up to 8 entries ahead (or, a few
times per sync, 256) to realign after types come or go, and falls back to hashing only for entries it can't
pair. A first version that hashed everything after the first difference took 1.5–1.7 ms per sync.

### Funnels, the client stock list, summaries and orders

Measured on 2026-12-04, the mean of two runs' medians, against two runs of `main` (`8a6f3e1`) the same day.
Allocations are from the first run of each.

| ID | Operation | main | Now | Change | Alloc main → now |
|---|---|---:|---:|---:|---|
| B1 | Packager stock summary rebuild after a network change | 1.10 ms | 526 µs | 2.1× faster | 1022 KB → 519 KB |
| B2a | Network summary (accurate), Packager summary cached | 300 µs | 178 µs | 1.7× faster | 500 KB → 469 KB |
| B2b | Network summary (accurate) after a network change | 1.59 ms | 806 µs | 2.0× faster | 1.9 MB → 1.4 MB |
| B3 | Package a 2,000-item order of one item | 3.09 ms | 2.09 ms | 1.5× faster | 1.1 MB → 584 KB |
| B4 | Package a 20-item-type order (100 of each) | 3.92 ms | 2.45 ms | 1.6× faster | 1.1 MB → 648 KB |
| B8d | Filtered funnel extract, plain item filter, item in the middle (was B8) | 374 µs | 64 µs | 5.8× faster | 352 KB → 0.5 KB |
| B8e | Filtered funnel extract, plain item filter, unstackable item (was B8c) | 766 µs | 138 µs | 5.6× faster | 708 KB → 1.3 KB |
| W1b | Stock sync check, summary rebuilt but stock unchanged | 373 µs | 252 µs | 1.5× faster | 340 KB → 340 KB |
| W2c | Stock sync send, counts only | 394 µs | 280 µs | 1.4× faster | 395 KB → 395 KB |
| W3 | Order 64 diamonds from the stock list | 1.46 ms | 677 µs | 2.2× faster | 1.9 MB → 994 KB |
| W4 | Order ingredients for 64 crafts of a 9-ingredient pattern | 1.75 ms | 992 µs | 1.8× faster | 2.0 MB → 1.0 MB |
| W5 | Recipe transfer for 8 crafts, all 9 ingredients from the network | 1.74 ms | 903 µs | 1.9× faster | 2.0 MB → 1.0 MB |
| W6a2 | Client stock list: counts update (apply delta + update by count) | 1.41 ms | 526 µs | 2.7× faster | 596 KB → 349 KB |
| W6a3 | Client stock list: one type out, one in (apply delta + update by name) | | 358 µs | | 333 KB |
| W6a4 | Client stock list: whole stock in another order (reopened screen) | | 4.21 ms | | 4.3 MB |

Everything else was within noise. The changes:

- **Funnels.**
  - A funnel or other filtered extractor whose filter is a single plain item (not a list, attribute or package
    filter) now only looks at that item's slots on a bridge.
  - Its filter can't pass any other item, so the result is the same as Create's full scan.
  - B8d and B8e are B8 and B8c taken that way. Chutes, and funnels with other filters, still scan every slot as
    B8 and B8c do.
- **Client stock list.**
  - The screen applies a stock delta to its sorted list directly. Entries that went are dropped, new entries are
    merged in, and an entry whose count changed only moves when the list is sorted by count.
  - Before, every update rebuilt and re-sorted the whole list: W6a2's 1.41 ms, which a one-type change also cost.
  - When the whole list arrives in a different order (W6a4), entries are matched by item, which keeps their
    names. That is a little cheaper than a first list (W6a1, about 5.5 ms). A reopened screen didn't get this:
    it started with a new view and paid W6a1 (see the next section).
  - Variants that tie in every sort, such as enchanted books, keep their order in the stock list.
- **Summaries.**
  - The bridge keeps one single-item stack per slot to list oversized stacks with, instead of copying one on every
    rebuild. Create's constructor mixin makes each `ItemStack` copy costly.
  - Summary maps are sized for the bridge's items up front.
- **Packaging.** While packaging an order, the bridge finds the ordered items' slots by lookup, instead of hashing
  every slot's item against the order.
- **Workbench orders.**
  - Orders count what they need link by link, without building the network's merged summary.
  - If that summary was already built in the same tick, they use it, so the counts include anything already
    ordered that tick.

### Stock sync skip, reopening the screen, and the idle tick

Measured on 2026-12-05, the mean of two runs' medians; W1c, W1d and W6a5 are new. The "Before" column is what the
same work cost through the old path in the same runs.

| ID | Operation | Before | Now | Change |
|---|---|---:|---:|---:|
| W1c | Stock sync, network unchanged (link check) | about 1.1 ms (W1d) | 0.4 µs | about 2,800× faster |
| W1d | Stock sync, network changed, stock the same (rebuild + compare) | | 1.14 ms | |
| W6a5 | Client stock list: reopened screen, held list + small delta | 7.4 ms (W6a1) | 545 µs | 13× faster |
| N0 | Server tick, large network idle: slowest tick | 15–17 ms | 1.1–4.3 ms | |

The changes:

- **Stock sync skip.**
  - Create's network summary cache lasts 20 ticks, the same as the workbench's sync interval, so every
    periodic sync rebuilt the network summary and compared all of it with what the client held (W1d), even
    with nothing changed.
  - Each link's Packager returns the same summary object until its inventory reports a new version, and link
    summaries are never changed once made. So the sync now first checks that every link returns the same
    objects as last time, and stops there if so (W1c).
  - Inventories that don't report versions return a new summary every time, so a network with one is checked in
    full, as before.
  - When something did change, the network summary is rebuilt from those link summaries, and screens on the
    same network share the build.
- **Reopening the screen.**
  - A reopened screen started with an empty view and sorted the whole list again (W6a1). The server had also
    forgotten what it sent, and sent the whole list (156 KB on this network) twice: once from the first periodic
    sync, and again when the screen asked for it.
  - Now the client keeps the last screen's list and sorted view, and the server keeps, per player, the sync of
    the last workbench screen they closed.
  - On reopening the same workbench, the screen shows the kept list straight away. If the server kept the same
    list (by sequence number, workbench and frequency), it sends only what changed since (W6a5), otherwise the
    whole list once. The periodic sync waits for the screen's request.
  - What's kept goes on logout, and on the server when it stops.
  - The first opening in a session still costs W6a1.
- **Idle tick (N0).**
  - A profile of 1,000 idle ticks found the idle tick is vanilla chunk ticking (about 75%) and Create's
    logistics manager (about 10%). The bridge showed up in one sample of 40.
  - The 15–17 ms "slowest tick" was the benchmark's own setup. The readiness check and description build the
    network's first, cold summary in the same tick the idle window started.
  - The window now starts a few ticks later. The median idle tick is unchanged at about 0.4 ms.

### Busy networks, funnel filters, sort changes and item names

Measured on 2026-12-05, the mean of two runs' medians, against two runs of `main` (`4998993`) the same day. N1
and N1s are new, and their "Before" is two runs of this branch before the bridge summary change. The other new
benchmarks are compared with the old path they replace, measured in the same runs.

| ID | Operation | Before | Now | Change |
|---|---|---:|---:|---:|
| B1 | Packager stock summary rebuild after a network change | 476 µs | 3.3 µs | 144× faster |
| B1b | Packager stock summary rebuild after a few item types changed | 478 µs | 4.8 µs | about 100× faster |
| B2b | Network summary (accurate) after a network change | 1.09 ms | 365 µs | 3.0× faster |
| W1d | Stock sync, network changed, stock the same (rebuild + compare) | 1.21 ms | 592 µs | 2.0× faster |
| W1e | Stock sync, a few item types changed (rebuild + delta) | 1.19 ms | 642 µs | 1.9× faster |
| W3 | Order 64 diamonds from the stock list | 916 µs | 259 µs | 3.5× faster |
| W4 | Order ingredients for 64 crafts of a 9-ingredient pattern | 1.23 ms | 491 µs | 2.5× faster |
| W5 | Recipe transfer for 8 crafts, all 9 ingredients from the network | 953 µs | 490 µs | 1.9× faster |
| B4 | Package a 20-item-type order (100 of each) | 2.79 ms | 1.97 ms | 1.4× faster |
| N1 | Server tick, busy network: median / mean / p95 | 237 / 421 / 2,660 µs | 225 / 334 / 1,147 µs | |
| N1s | Busy network, once a second: stock sync + gauge summary | 2.75 ms | 1.13 ms | 2.4× faster |
| B8f | Filtered funnel extract, list filter, item in the middle | 367 µs (B8) | 62 µs | 5.9× faster |
| B8g | Filtered funnel extract, list filter, unstackable item | 725 µs (B8c) | 140 µs | 5.2× faster |
| B8h | Filtered funnel extract, list filter, first extract after setting it | 367–725 µs | 147 µs | |
| W6c2 | Client stock list: change sort back (order kept) | 3.08 ms (W6c) | 181 µs | 17× faster |
| W6a6 | Client stock list: first stock, names kept (another workbench) | 5.9 ms (W6a1) | 4.4 ms | 1.4× faster |

Everything else was within noise, including W6a1, the first stock list of a session. The changes:

- **Busy networks (N1).**
  - N1 runs 400 real server ticks on the test network. Every tick, five item types change count, and once a
    second a workbench screen syncs its stock and a factory gauge reads the network summary.
  - It runs last, after the other benchmarks, so its code is compiled as on a server that has been up a while.
    Run first, the once-a-second work measured about 6 ms, mostly in code the JIT hadn't compiled yet.
  - Before this change, that work (N1s) was a third of the mean busy tick. Most of it was the bridge's Packager
    summary (B1b), the network summary built from it, and the delta to the screen (W1e).
- **Bridge summaries built from the last one.**
  - While the bridge's slot layout is unchanged, a Packager's new summary of the bridge starts as a copy of the
    last one's item map. Only the items whose slots changed since are listed again, so unchanged items share
    their entries with the last summary. A new item type, or more than an eighth of the slots changing, still
    builds it in full.
  - Create changes a Packager's previous summary in one place: `submitNewArrivals` subtracts the new summary from
    it to report arrivals to factory gauges and Stock Links that are waiting on items. For a bridge, it now gets a
    copy to change instead. Create only gets that far when something is waiting.
  - Everything that reads the bridge's stock through its Packager benefits: the network summary (B2b),
    workbench orders (W3–W5), the stock sync (W1d, W1e) and packaging (B4).
  - The rest of N1s is mostly the network summary and the delta. Syncing the screen from the changed items alone
    would remove most of that, but it would mean rewriting the sync, and it was left out.
- **Funnels and chutes with list or attribute filters.**
  - A funnel whose filter is a list or attribute filter now only looks at the bridge slots the filter passes.
    Which slots those are is worked out once per filter setting, slot layout and data reload, then reused.
  - Only for filters whose tests don't read the stack count: plain and list filters, and attribute filters using
    only Create's own attributes. Other mods' attributes might read the count, so those funnels still scan every
    slot. So do chutes, which have no filter.
- **Sort changes.** The stock list keeps each order it has been sorted in until the stock changes, so switching
  back to a sort already shown doesn't sort again (W6c2). The first switch to a sort still costs W6c.
- **Item names.**
  - The names of items without components are kept for the rest of the session, until the language or resource
    packs change. A second workbench, or a whole new list, then skips most of the naming (W6a6).
  - Variants with components are still named each time. Keeping theirs as well made the first list of a session
    2–4 ms slower, since each lookup has to hash the components.
  - The first list of a session (W6a1) is about 40% sorting by name and 16% naming, by profile.
- **Not changed.**
  - The server's copy of each stack for the whole list (W2): Create's summaries of plain chests hold the chests'
    own stacks, which change later, so the copies are needed.
  - Packaging (B3, B4): about a third of it is Create's own loop over every slot for each of a package's nine
    slots. Showing the Packager only the ordered items' slots while it packages would cut most of that, but
    anything else reading the bridge meanwhile would see the short list, so it was left out.

## Not measured

- The JEI recipe-transfer stock lookup, because JEI isn't on the benchmark server. It's a single pass over the
  stock list per update.
