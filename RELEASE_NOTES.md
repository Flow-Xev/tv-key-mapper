## What's new in 1.7

### Sticks and triggers fixed for more controllers
- **No more stuck sticks or held triggers.** Each stick is centered on the middle of its range again. 1.5 trusted the value read at startup, which is often 0 before the first input, so some pads (0 to 255 range) showed sticks stuck down-right and triggers held. Small drift is still handled by the deadzone.
- **Smarter right-stick detection.** Pads with separate GAS/BRAKE triggers, or with triggers that rest on the RX/RY axes, now use Z/RZ for the right stick, so the camera no longer moves when you press a trigger.
- **X and Y move together.** Sticks update once per controller report instead of once per axis, so diagonals are smooth and don't zigzag.
- L2/R2 count as pressed past about a quarter of the way.

### Camera (right stick)
- Touches down first, then starts dragging on the next frame, so games see a clean swipe and don't miss the start.
- About 60% faster at the same speed setting, with a longer swipe before it re-centers (38% of screen height, up from 25%).

### New: live status screen
- The Controllers page now has a **Status** item. Press it to refresh. It shows:
  - which controllers the engine found and which axes it uses for the right stick
  - how many input events it has read and the last stick positions
  - the last layout it loaded
  - how many touches were sent or failed, and the last error
- If the engine isn't running, it says so, so you can check Shizuku or Accessibility.
