## What's new in 1.5

### Smoother, more accurate sticks
- **Proportional movement.** A light push now moves the on-screen finger a little and a full push moves it all the way. Before, any push past the deadzone jumped straight to full travel.
- **No more jump at the deadzone edge.** The range past the deadzone is rescaled, so movement starts from zero instead of snapping.
- **Response curve.** Small pushes give fine aiming, big pushes still reach the full radius.
- **Better calibration.** Each stick's real resting position is read from the controller instead of assuming the middle of its range, and tiny jitter at rest is ignored. This fixes drift and "stuck" fingers on worn pads.

### Camera (right stick) rewritten
- Speed is now based on real elapsed time, so the camera turns at the same rate even when the system is busy. No more "sometimes too much, sometimes nothing".
- Reversing direction responds instantly.
- Every swipe has the same length, and it restarts cleanly from the anchor at the edge.
- Releasing the stick lifts the finger and resets, so the next push starts fresh.

### Fewer glitches
- Touches are always kept inside the screen. Off-screen touches used to look like dead or stuck input.
- Sub-pixel noise is filtered out, so the system isn't flooded with tiny move events.
- Controllers plugged in or turned on are picked up in about 2 seconds instead of 5.

### New settings
- **Stick deadzone:** Tight, Small, Normal, or Wide (for drifting sticks).
- **Stick response:** Linear, Balanced, or Precise near center.

### Fixes
- L2/R2 triggers count as pressed past halfway, so they no longer stay held down at rest after the new calibration.
