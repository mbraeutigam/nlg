# Provenance record (PROVENANCE.yaml)

Every dataset under `lab/data/` has a `PROVENANCE.yaml` file (docs/36, measure C8). It states where the data comes from, under which conditions it is used, how it was produced and what is still open.

Rules:
- Use identifiers only (DS-01 … DS-22, V-01 … V-05, L-01/L-02; since 12.11.2026 the film data itself carries the identifier `keine`). The mapping to manufacturers and products exists only in `lab/private/` (gitignored).
- Invent nothing. What is not documented goes under `offene_fragen` or is marked `unbekannt`.
- The test `BrandNamesTest` checks these files as well.

## Locations

| File | Applies to |
|---|---|
| `data/film/<film>/PROVENANCE.yaml` | Film model data from our own parametric model, `eigene Näherung` (own approximation) (56 folders: 13 families × 100 / 200 / 400 / 800 and four Cinema Night Glow variants, which are derived presets; as of 14.11.2026) |
| `data/print/<id>/PROVENANCE.yaml` | Print film and paper data from our own model (2 folders) |
| `data/scan/neutral/`, `data/test/` | one dataset each |
| `data/filter/<id>/PROVENANCE.yaml` | Transmission of lens filters with an own curve (`didym`), `own approximation` |
| `data/packs/PROVENANCE.yaml` | Base pack of the app (CIE tables, upsampling); it is kept here and not in the app assets because everything under `packs/` is signed and shipped |

## Fields

| Field | Content |
|---|---|
| `dataset` | Path of the dataset |
| `kennung` | Identifier of the source (DS-xx), otherwise `keine` |
| `beschreibung` | What the data is, scope |
| `herkunft.quelle` | Where from: datasheet identifier, library, own measurement |
| `herkunft.art` | Datasheet measurements / own measurement / derived / standard table / placeholder / own approximation |
| `lizenz.rechtslage` | Honest assessment of the rights, not legal advice |
| `lizenz.weitergabe` | Whether and how the data is passed on |
| `lizenz.kommerziell` | Commercial use: ja / nein / unklar (yes / no / unclear), with a note |
| `verarbeitung.schritte` | The steps from the source to the dataset |
| `verarbeitung.skripte` | Scripts with path |
| `erzeugt_am` | Date of the first Git commit (comment: hash) |
| `stand` | Date of the last Git commit (comment: hash) |
| `offene_fragen` | What still needs to be clarified |

`stand` is the date of the last change in Git. It does not say that the data was re-checked at that time.

## Maintenance

Whoever creates or regenerates a dataset updates the file in the same commit. `tools/build_film.py` writes the file for films and outputs itself. The push tables live per film under `data/film/<id>/push.csv`.
