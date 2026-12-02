"""Lab plugin of the silver retention on the cinema print nlg.op.silver-retention-print (module
silver_retention_print, lab only; schema from module.yaml).

Bleach bath skipped on the print (13, §5.1): deep black, less color. Spectrum and installation into the dye model
(silver_spectrum, install_silver) are shared by the module with silver_retention via nlglab.effects.silver (until
Plan 5b, task 5 via nlglab.modkit). Until Plan 5a, task 7 the code lived in nlglab/plugins/creative_process.py
(_SilverBase, SilverRetentionPrint); moved here unchanged.
"""

from __future__ import annotations

from nlglab.effects.silver import install_silver
from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["PLUGIN", "SilverRetentionPrint"]


class SilverRetentionPrint(Plugin):
    """Bleach bath skipped on the cinema print: deep black, less color."""

    id = "nlg.op.silver-retention-print"
    version = "0.1.0"
    title = "Silver retention (print)"
    domain_in = "film.density"
    domain_out = "film.density"
    schema = plugin_schema("silver_retention_print")

    def prepare(self, ctx) -> None:
        if "print_fog" not in ctx.extras:
            raise RuntimeError(f"{self.id} needs a print copy before it (output Cinema Print).")
        install_silver(ctx, self.values, ctx.extras["print_fog"], self.id)
        if self.values["compensate"]:  # the lab re-determines the printing lights with the silver
            ctx.extras["print_plugin"].retime()

    def apply(self, data, ctx):
        return data  # the silver is in the dye model (component), the dye amounts stay


PLUGIN = SilverRetentionPrint
