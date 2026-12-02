"""CSV tables: a typo row or descending wavelengths are errors, not silently skipped (audit 2026-12-01)."""

import pytest

from nlglab.spectral import load_spectrum, read_csv_table


def test_header_before_data_is_skipped(tmp_path):
    f = tmp_path / "a.csv"
    f.write_text("# comment\nwavelength,value\n380,0.1\n# note\n390,0.2\n", encoding="utf-8")
    assert read_csv_table(f).tolist() == [[380.0, 0.1], [390.0, 0.2]]


def test_text_row_after_data_is_an_error(tmp_path):
    f = tmp_path / "a.csv"
    f.write_text("wavelength,value\n380,0.1\n39O,0.2\n400,0.3\n", encoding="utf-8")
    with pytest.raises(ValueError, match="line 3"):
        read_csv_table(f)


def test_descending_wavelengths_are_an_error(tmp_path):
    f = tmp_path / "a.csv"
    f.write_text("380,0.1\n400,0.2\n390,0.3\n", encoding="utf-8")
    with pytest.raises(ValueError, match="strictly increasing"):
        load_spectrum(f)
