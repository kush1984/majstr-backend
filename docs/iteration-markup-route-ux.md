# Photo markup: millimetres, ending a route, the scale from a wall reference (PWA 1.112.2, PWA-only)

- **Status:** ✅ code + tests, not pushed (owner's OK pending).
- **Migration:** none. **Backend:** none.

## Goal (owner, 2026-12-17, a plan marked up on a computer)

1. Millimetres beside cm and m.
2. Ending a route was confusing: on a computer the dashed leg followed the mouse down to the buttons
   (the crosshair stayed clamped at the photo's bottom edge), and «＋» there added a stray corner.
3. «It knows some sizes already — why no approximate length?» — with a wall reference and no typed
   dimension, a route with any corner outside the reference stayed «?».
4. (Question) Who picks the estimate positions — answered: not AI; `toEstimate.ts` scores HIS catalog
   by name words and unit, remembers his last pick per kind, pre-fills only one clear winner, adds
   nothing until he taps.

## What shipped

- `MarkupUnit` = `'mm' | 'cm' | 'm'` (`MARKUP_UNITS`); mm is a whole number (the keypad hides «,»). Stored
  values were always mm; an older app reads a layer kept in mm as cm (its own fallback) — values unchanged.
- `mmPerPx`: no typed dimension → a wall reference with both sizes gives the scale (its perimeter in mm
  over its perimeter on the photo), so routes off the reference are «≈ N м». A typed dimension still wins.
- `finishRoute` takes the crosshair: the route ends THERE unless that is its last corner (one corner +
  a crosshair elsewhere = a two-corner route). No crosshair (mouse off the photo, Enter, double click) =
  ends on the last corner. «＋» says «Поворот». New `routeUndo` («↶», Esc, Backspace).
- Computer (`(hover: hover) and (pointer: fine)`): the crosshair and the dashed leg hide while the mouse
  is off the photo and come back on return — the route under way is kept; a click places a corner (as
  before), double click / Enter finish, Esc / Backspace take the last corner back; the «＋» button gives
  way to that line of keys. A phone works as before, plus «↶» and ending at the crosshair.

## Tests

`markupRouteUx.test.ts` — mm parse/format/persist; finish at the crosshair (added, not doubled, one
corner + crosshair, no crosshair); «↶» down to no route; the reference's scale, a route past its edge,
no scale from a reference without sizes.

## Follow-up: the nearest socket (2026-12-18, PWA 1.113.1, b7c6ec9)

A cable end snaps to the NEAREST point within a finger (`markupAim.aim`), not the last one placed: with two
sockets side by side the route dropped onto the newer one and ran aslant past the socket under the finger
(owner). `markupAim.test.ts` holds it.
