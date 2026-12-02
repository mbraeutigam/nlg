import numpy as np

from nlglab.sources import chart
from nlglab.spectral import cmfs
from nlglab.upsampling import get_table, model_setup, reflectance, xyz_to_lab


def test_gray_is_flat_and_exact():
    table = get_table()
    for g in (0.02, 0.18, 0.5, 0.9):
        c, err = table.fit_rgb(np.array([[g, g, g]]))
        r = reflectance(c)[0]
        assert np.ptp(r) < 1e-3
        assert abs(r.mean() - g) < 0.003


def test_colorchecker_roundtrip_under_d65():
    """Measured spectra → XYZ → BT.2020 → upsampling → XYZ: ΔE76 < 0.5 for all 24 patches."""
    a, white, m = model_setup()
    xyz = chart.reflectances() @ a
    rgb = xyz @ np.linalg.inv(m).T
    c, err = get_table().fit_rgb(rgb)
    de = np.linalg.norm(xyz_to_lab(reflectance(c) @ a, white) - xyz_to_lab(xyz, white), axis=1)
    assert de.max() < 0.5


def test_cached_table_is_rejected_when_model_setup_changes(tmp_path, monkeypatch):
    from nlglab import upsampling

    small = upsampling.JakobHanikaTable(np.linspace(0.01, 1.0, 2), np.zeros((3, 2, 2, 2, 3)), np.zeros((3, 2, 2, 2)))
    path = tmp_path / "t.npz"
    small.save(path)
    assert upsampling.JakobHanikaTable.load(path) is not None
    monkeypatch.setattr(upsampling, "setup_hash", lambda: "other model")
    assert upsampling.JakobHanikaTable.load(path) is None
