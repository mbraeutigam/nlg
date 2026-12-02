# Module "irradiation": Irradiation

Light scattering in the emulsion as a Gaussian kernel per layer (lab plugin `nlg.op.irradiation`).

Lab only (`lab_only: true`, R47): no shader, engine or app part, all controls `art: lab`, no parity with the engine.

## Source and License

Project documentation docs/02 §2.3 (light scattering as a Gaussian kernel per layer). The Gaussian model is textbook knowledge. Open: `module.yaml` calls the kernel widths "fitted to the MTF of the data sheet"; the origin of the numerical values is not documented and must be clarified before a release. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license. Lab only, no device: the module has no shader part and no app part.
