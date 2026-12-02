# Module "pinhole": Pinhole camera

Pinhole camera or zone plate instead of a lens (lab plugin `nlg.op.pinhole`).

Lab only (`lab_only: true`, R47): no shader, engine or app part, all controls `art: lab`, no parity with the engine.

## Files

- `module.yaml`, `lab.py` (plugin, `pinhole_kernels`, `pinhole_vignetting`, exact path).
- Light sources: `SCENE_OP = scene_op` in `lab.py`. The generator enters it into the table `SCENE_OPS` of the registry,
  via which `scene_optics` applies the pinhole camera to light sources. Modules do not import one another.
- Imports from `nlglab`: `masks`, `modkit` (basic building blocks such as `disk_kernel`, `gauss_kernel`), `module_bake`,
  `modules_schema`, `plugin_base`.

## Source and License

Project documentation docs/13 §3.8. Textbook optics: Airy disk, Rayleigh optimum of the pinhole size D ≈ 1.9 · √(f · λ), cos⁴ law of the edge falloff and zone plate with f = r₁² / λ. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license. Lab only, no device: the module has no shader part and no app part.
