# Module "lantern_slide": Glass lantern slide (Laternbild)

A lantern slide is a positive on a glass plate, made for the projection lantern. A black paper mask with a cut opening
lies on the picture, a second glass covers it, and black tape around all four edges binds the two glasses together. Many
slides were tinted by hand. The module shows the bound slide against a lamp: the picture is seen through the opening,
paper and tape stop the light and show only the little light that falls on them from the front. Hook `aging.color`,
order 600: after everything that forms or ages the picture (`aging` 100 … `image_transfer` 510), before the slide is
scanned (620) or projected (680).

- Scale: the short side of the image crop is 82.55 mm (3¼ inch). Both usual formats have this side: 3¼ × 3¼ inch
  (British) and 3¼ × 4 inch (American); the continental 85 × 100 mm is close to it. s = mm per pixel, q = position in mm
  from the centre of the crop (crop fractions `frame_w`, `frame_h`, swapped when scene and output are oriented
  differently, as in `projector`). Portrait and landscape give the same slide.
- Paper mask: the opening is a rounded rectangle, `mask_mm` inside the edge of the glass, corner radius = `corner` · half
  of its short side. o = signed distance to it, paper where o > 0: linear 0.012 (black paper under the cover glass).
- Binding tape: from the edge of the glass to `tape_mm`, laid by hand: the edge wanders by ± 0.3 mm (value noise on
  15 mm). Linear 0.035 with fibres of paper or cloth: factor 1 ± 0.4 from the mean of two value noises on 1.4 × 0.12 mm in
  two crossing directions (+ 0.5 and − 0.6 rad), less when a pixel is wider than a fibre. The tape is lighter than the
  mask, because it lies on the glass and scatters the light of the room.
- Edges smoothed over ± 0.7 px. Mixed with `amount`.
- Hand tinting: `hand_color` works in `print.color`, so its colours lie in the picture below the mask. Both together give
  the tinted slide (`hand_color` needs a black-and-white image).

| Control | Default | Meaning |
|---|---|---|
| `lantern_slide.amount` | 0 | Coverage of mask and tape (0 = off) |
| `lantern_slide.mask_mm` | 9 | Edge of the glass to the opening, 4 … 20 mm on the slide |
| `lantern_slide.corner` | 0.15 | Corner rounding of the opening (0 = square corners, 1 = circle or round ends) |
| `lantern_slide.tape_mm` | 5 | Width of the tape on the front, 2 … 10 mm on the slide |

- **Why not a kind of `carrier_border`:** its border is light that passes beside the negative, so it is part of the print:
  it is drawn at order 90 and ages with the print. Mask and tape are opaque materials on the finished slide. They must
  lie above ageing, paper and dust, so the order in the hook differs (600). The scale differs too (mm on the glass plate,
  not on 35 mm film), and the controls have no common meaning. The film border "slide mount" (docs/31) is an export of
  the gallery and cannot show the slide in the viewfinder or under `scanner` and `projector`.
- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_lantern_slide.py`, parity cases `lantern_slide` (with a crop) and `lantern_slide_round`.
- Limits: the slide has the aspect ratio of the output frame, not that of a 3¼ × 4 inch plate; the mask covers the outer
  part of the image (a module on the output cannot shrink the image). The opening is symmetric: no arched top, because
  that needs the direction "up" of the photo (input `orientation`, as in `haze`). No labels, no marking dots, no cracks in
  the glass. In `projector` the tape stays visible as a faint edge, a real slide carrier hides it. Grey values of paper
  and tape are fixed.

## Source and License

Formats and construction (paper mask under the cover glass, black binding tape): facts of museum and library
descriptions of lantern slides (Museums Victoria, Winterthur Library, Royal Irish Academy); no text or image taken over.
Signed distance to a rounded rectangle: elementary geometry. Grey values, tape width and fibres are own choices, no
measured data. Integer hash lowbias32 (Chris Wellons, hash-prospector, Unlicense), as in the core. Own implementation
based on general expertise. Method implemented independently, no code or text taken over. The code of the module is the
project's own code and is under the repository's license.
