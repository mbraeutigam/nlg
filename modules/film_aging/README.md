# Module "film_aging": film aging

Expired film: fog, loss of speed and contrast per layer (lab plugin `nlg.op.aging`). Not to be confused with the shader module `aging` (fading, yellowing).

Lab only (`lab_only: true`, R47): no shader, engine or app part, all controls `art: lab`, no parity with the engine.

## Source and License

Project documentation docs/13 §5.3 (estimate of the aging per layer). The storage follows the Arrhenius equation (activation energy, gas constant R, textbook knowledge). Method implemented independently, no code or text taken over. The code of the module is the project's own code and is under the license of the repository. Lab only, no device: the module has no shader part and no app part.
