# Module "starburst": Stars

Aperture stars or star filters through diffraction (lab plugin `nlg.op.starburst`).

Lab only (`lab_only: true`, R47): no shader, engine or app part, all controls `art: lab`, no parity with the engine.

## Files

- `module.yaml`, `lab.py` (plugin, diffraction kernels `spike_kernel`, `starburst_directions`, `starburst_kernels`, exact path).
- Light sources: `SCENE_OP = scene_op` in `lab.py`. The generator enters it into the table `SCENE_OPS` of the registry,
  via which `scene_optics` draws the stars on light sources. Modules do not import one another.
- Imports from `nlglab`: `modkit` (basic building blocks such as `convolve_primaries`), `module_bake`, `modules_schema`, `plugin_base`.

## Source and License

Project documentation docs/13 §3.4. Textbook optics: Fraunhofer diffraction at edges and at the line grating. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license. Lab only, no device: the module has no shader part and no app part.
