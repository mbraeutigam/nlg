"""Family packages: domain logic that a family of modules shares (Plan 5b, task 5, scope cut 7).

nlglab.modkit contains only effect-neutral infrastructure. What belongs to one effect lives in the module folder; if
several modules share the same effect, it lives here, one file per family with its own entry in
modules_schema.ALLOWED_LAB_IMPORTS:

- nlglab.effects.sabattier: development progress and Mackie lines (sabattier_film, sabattier_paper)
- nlglab.effects.silver: retained silver in the dye model (silver_retention, silver_retention_print)
- nlglab.effects.plate: spectral sensitivity of early plates (collodion, daguerreotype)

Every name in __all__ of a family package is used by at least two files, otherwise it belongs in the one module
(lab/tests/test_modkit.py::test_modkit_is_effect_neutral). Like modkit, the family packages import neither
nlglab.plugins nor nlglab.preview.
"""
