# Link summaries by simulation-time window

`htc.report-manager.link-summary-window-ticks` (`HTC_LINK_SUMMARY_WINDOW_TICKS`)
is a positive integer. Its default, `1`, preserves the existing
`sumo_summary_step` records. Values greater than one accumulate checkpointed
sufficient statistics and emit `sumo_summary_window` records through the usual
report pipeline. No per-step output records are buffered in memory.

This setting changes observation only. Physics ticks, vehicle dynamics,
interactions, routes and individual trip reports retain their original cadence.
For the Berlin benchmark the physics tick is **0.1 seconds**, and the observation
window is **100 ticks (10 seconds)**. Parquet batching remains a separate setting.

Windows use half-open tick intervals aligned to multiples of the configured
width. A boundary is closed before processing the next window's events. An idle
link closes its pending segment when its existing empty-link grace period ends;
no extra simulation wake is scheduled for reporting. A later reactivation in the
same aligned window produces a disjoint segment. Horizon finalization and legacy
destruction close the remaining partial segment; repeated flushes emit nothing.
No empty window records are generated for links that never handled traffic.

The `window_begin`/`window_end` fields are seconds; `tick` is the final included
tick and `time` is the exclusive interval end. `partial` identifies segments
shorter than the configured window. Idle gaps inside a segment contribute zero
occupancy. `sampled_steps` and `sampled_seconds` expose the actual observations.
Consumers must use the interval fields rather than assume every row spans 10 s.

- `inserted` and `arrived` sum all entry/exit events in the interval, including
  events between sampled steps. They are link traversals, not complete trips.
- `loaded`, `ended` and `discarded` remain cumulative counters at the cut. Do not
  add cumulative counters across windows.
- `running`, `waiting` and `halting` are time averages, including idle ticks.
  `vehicle_seconds` and `halting_vehicle_seconds` retain their integrals.
- `meanSpeed` and `meanSpeedRelative` are weighted by vehicle observations.
  `vehicle_samples`, `speed_sum` and `relative_speed_sum` support exact rollups.
- `meanTravelTime` and `meanWaitingTime` describe vehicles registered on the link
  at each observation, weighted by `registered_vehicle_samples`. Their sums are
  exposed separately. They do not replace completed-trip duration/waiting time.
- `duration` sums the existing per-tick processing milliseconds; it is not the
  simulated interval length or an end-to-end benchmark timer.

Window statistics live in `LinkMetricsState`, so JSON checkpoints and migration
snapshots carry the unfinished aggregate. Restoring a checkpoint restores both
the counters and the sampling frontier before replay. Both `hybrid` and
`mobility` use the same contract.

A long active interval normally reduces summary records by approximately the
window width. Short traffic bursts and partial final windows also produce
records, so the reduction is not guaranteed to be exactly 100-fold. Sampling
still computes statistics at physics steps; the change primarily reduces report
messages, serialization and output volume. No full Berlin performance claim has
been measured by this preparation.
