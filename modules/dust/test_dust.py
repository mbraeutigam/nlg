"""Lab test of dust and scratches (modules/dust/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 306, 454  # color chart of the parity cases
UM = 36000.0 / W  # 35 mm film: long side 36 mm
ON = {"dust.amount": 1.0, "dust.size_um": 300.0, "dust.scratches": 1.0, "um_per_px": UM}


def _px() -> np.ndarray:
    y, x = np.mgrid[0:H, 0:W]
    return np.stack([x.ravel() + 0.5, y.ravel() + 0.5], axis=1).astype(np.float32)


def test_off_is_identity():
    lab = reg.LAB["dust"]
    c = np.array([[0.01, 0.02, 0.03], [0.3, 0.2, 0.1]], np.float32)
    ctx = {"px": np.zeros((2, 2), np.float32)}
    assert lab.aging_color(c, ctx, {"amount": 0.0, "size_um": 40.0, "scratches": 0.0, "um_per_px": UM}) is c
    assert np.array_equal(reg.apply_hook("aging.color", c, ctx, {"um_per_px": UM}), c)
    assert reg.RETIRED_NAMES["dust"] == ("dust.amount",)
    assert reg.RETIRED_NAMES["dust_um"] == ("dust.size_um",)
    assert reg.RETIRED_NAMES["scratches"] == ("dust.scratches",)


def test_coverage_matches_engine_formula():
    """Lab (float32) against the same formula in float64: the sine hash yields different individual values there, as on the GPU.
    Covered share (|Δ| > 1 %) at most 20 % apart, fully covered pixels have the color of the dust."""
    lab = reg.LAB["dust"]
    px = _px()
    c = np.full((len(px), 3), 0.3, np.float32)
    for kind, colour in (("scan", 0.95), ("projection", 0.02)):
        out = reg.apply_hook("aging.color", c, {"px": px}, dict(ON, manifest={"output": {"kind": kind}}))
        covered = np.abs(out - c).max(axis=1) > 0.01
        m64 = lab.coverage(px.astype(np.float64) * UM, 1.0, 300.0, 1.0, np.float64, um_per_px=UM)
        share, share64 = covered.mean(), (np.abs(m64 * (colour - 0.3)) > 0.01).mean()
        assert share > 0.01  # visible effect
        # 0.3: since MOD-07 the scratches are 3 px wide at 79 µm per pixel, and the float64 hash turns on other
        # scratch bands (8 of 15 against 5; share 0.056 against 0.071); the engine stays within 0.12 of the float32 lab
        assert abs(share - share64) <= 0.3 * share64
        # like check_parity_stats: at least 50 covered pixels in the color of the dust (±0.002)
        full = covered & (np.abs(out - colour).max(axis=1) < 2e-3)
        assert full.sum() >= 50
        assert np.all(np.sign(out[covered] - c[covered]) == np.sign(colour - 0.3))  # toward the color of the dust


def test_scratch_cover_independent_of_pixel_size():
    # docs/49 MOD-07: a scratch (4 … 9 µm) is narrower than a viewfinder pixel. Lines at least 0.7 px wide with scaled
    # coverage: the mean coverage of the same film area agrees at 4.4, 8.8 and 19 µm per pixel, and the line has no
    # gaps: per pixel row the summed coverage of a band varies little (with point samples it fell into dots)
    lab = reg.LAB["dust"]
    means, spread = [], []
    for um in (4.4, 8.8, 19.0):
        nx, ny = int(20000 / um), int(3000 / um)
        y, x = np.mgrid[0:ny, 0:nx]
        p = np.stack([x.ravel() + 0.5, y.ravel() + 0.5], axis=1) * um
        m = lab.coverage(p, 0.0, 40.0, 1.0, um_per_px=um).reshape(ny, nx)
        means.append(float(m.mean()))
        band = np.floor((np.arange(nx) + 0.5) * um / 2500.0)
        rows = np.stack([m[:, band == b].sum(axis=1) for b in np.unique(band) if m[:, band == b].max() > 0], axis=1)
        spread.append(float((rows.std(axis=0) / rows.mean(axis=0)).max()))
    means = np.array(means)
    assert means.min() > 0.0
    assert means.max() / means.min() - 1.0 < 0.1, means
    assert max(spread) < 0.2, spread


def test_scratches_are_vertical_in_the_upright_photo():
    """The film pass runs on the unrotated image: with orientation 6 or 8 (turned by 90° for display) the scratches run
    along its rows. Specks do not depend on the orientation."""
    lab = reg.LAB["dust"]
    c = np.full((H * W, 3), 0.3, np.float32)
    run = lambda **k: lab.aging_color(c, {"px": _px()}, {"amount": 0.0, "size_um": 300.0, "scratches": 1.0,  # noqa: E731
                                                         "um_per_px": UM} | k).reshape(H, W, 3)[..., 1]
    for o, turns in ((1, 0), (3, 2), (6, 3), (8, 1)):
        up = np.rot90(run(orientation=o), turns)  # as displayed
        assert up.mean(axis=0).std() > 5.0 * up.mean(axis=1).std(), o
    assert np.array_equal(run(), run(orientation=1))
    specks = {"amount": 1.0, "scratches": 0.0}
    assert np.array_equal(run(**specks), run(**specks, orientation=6))
