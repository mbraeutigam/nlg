# Module "filter": lens filters

Color, gray and conversion filters in front of the lens as spectral transmission (lab plugin `nlg.mod.filter`).

Lab only (`lab_only: true`, R47): no shader, engine or app part, all controls `art: lab`, no parity with the engine.

## Source and License

Project documentation docs/13 §3.2, docs/01 §4 and docs/06 (filter names). The edge filters are a logistic edge over the wavelength, the conversion filters the ratio of two Planck spectra (Planck's radiation law, textbook knowledge). Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the license of the repository. Lab only, no device: the module has no shader part and no app part.
