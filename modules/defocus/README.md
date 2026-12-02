# Module "defocus": defocus

Bokeh from a depth map with depth layers (lab plugin `nlg.op.defocus`). The construction rules from the patent review (docs/39 §14) are in `lab.py`.

Lab only (`lab_only: true`, R47): no shader, engine or app part, all controls `art: lab`, no parity with the engine.

## Source and License

Project documentation docs/03 §2 to §4, docs/35 K6, docs/42 and docs/43. The construction rules from the patent review (docs/39 §14) are in `lab.py` and apply to every change. The basis is the thin lens (textbook optics). Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the license of the repository. Lab only, no device: the module has no shader part and no app part.
