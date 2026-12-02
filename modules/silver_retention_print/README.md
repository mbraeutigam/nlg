# Module "silver_retention_print": Silver retention on the print

Bleach bath skipped on the cinema print (lab plugin `nlg.op.silver-retention-print`).

Lab only (`lab_only: true`, R47): no shader, engine or app part, all controls `art: lab`, no parity with the engine.

## Files

- `module.yaml`, `lab.py` (plugin).
- Imports from `nlglab`: `effects.silver` (`install_silver`, shared with the sibling module for negative and print),
  `modules_schema`, `plugin_base`.

## Source and License

Project documentation docs/13 §5.1. The densities of silver and dye add up according to Lambert-Beer (textbook knowledge). Otherwise: own implementation based on general expertise. Method implemented independently, no code or text taken over. The module's code is the project's own code and is covered by the repository's license. Lab only, no device: the module has no shader part and no app part.
