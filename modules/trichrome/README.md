# Module "trichrome": Three-colour separation (Dreifarbenauszug)

Before integral colour films, colour photographs were made from three black-and-white negatives exposed one after
another through a red, a green and a blue filter (sequential separation, around 1900 to 1915). The three records were
combined later by projection or printing. Everything that stood still is in correct colour. Everything that moved
between the three exposures (water, leaves, clouds, people) appears three times, each time in only one colour: red,
green and blue fringes, and white where the three records overlap again.

The app takes the three exposures as a burst: the trigger frame and two further raw frames at the interval
`interval_s` (docs/50 C1, "Design"). The film layers play the part of the three filters: each layer takes its
exposure from its own frame.

- Hook `exposure.sum`, order 120 (after `multi_exposure` 100, before `preflash` 150): H′ = mix(H, (H_r of frame 1,
  H_g of frame 2, H_b of frame 3), amount), per pixel and per layer in linear H.
- Frames: the further frames come in the texture `multi_exposure.sum` (no texture of its own). While the multiple
  exposure is not selected, the caller adds burst frames with `burst_frame_weights` (`modules/multi_exposure`):
  frame 2 only into the green layer, frame 3 only into the blue layer, each exposed with the time of the main exposure.
  The main exposure (frame 1) gives the red layer.
- Off (identity): amount 0, the multiple exposure selected (the texture then holds its partial exposures), or fewer
  than two further frames. A photo taken without the burst therefore stays unchanged.
- Alignment: the capture shifts frames 2 and 3 globally onto frame 1 in Bayer space before they are stored
  (`align_burst_dngs`, `engine/src/develop/merge.cpp`), so only real motion gives fringes, not the shake of the hand.

| Control | Default | Meaning |
|---|---|---|
| `trichrome.amount` | 0 | Share of the separate records (0 = off, 1 = each layer only from its own frame); on = the shutter takes three frames |
| `trichrome.interval_s` | 0.5 s | 0.2 … 2 s between the frames; read by the capture only (no effect on the rendering) |

- Viewfinder (`viewfinder: approx`): the live image is the static scene (`trichrome_exposure_sum_viewfinder` is the
  identity). For a static scene the photo looks the same; the fringes come only from motion between the frames, and the
  viewfinder has no frames of the past.
- Lab: the frame sequence is the input `render(exposures=…)`; frames 2 and 3 are exposed with the core function
  `expose` (time of the first frame), as `multi_exposure_src` does.
- Tests: `test_trichrome.py`; parity cases `trichrome` and `trichrome_half` (two further frames: the chart moved 6 and
  12 px to the right, `burst_frames` from `parity_info`, written per case), `trichrome_single` (no further frames:
  identity).
- Limits: each frame is metered on its own when it is developed, as with the multiple exposure; a large moving subject
  in the centre can make the three records differ slightly in brightness. The frames have the exposure of the auto mode
  of the viewfinder stream (no manual exposure needed).

## Source and License

Sequential three-colour separation through red, green and blue filters: public-domain history of colour photography
(J. C. Maxwell 1861, L. Ducos du Hauron 1869, the travelling cameras of the early 1900s); only the physical principle is
used. Own implementation based on general expertise. Method implemented independently, no code or text taken over.
The code of the module is the project's own code and is under the repository's license.
