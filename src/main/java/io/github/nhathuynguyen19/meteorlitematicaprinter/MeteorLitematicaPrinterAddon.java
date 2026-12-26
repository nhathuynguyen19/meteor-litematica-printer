package io.github.nhathuynguyen19.meteorlitematicaprinter;

import io.github.nhathuynguyen19.meteorlitematicaprinter.modules.LitematicaPrinterModule;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.item.Items;

/**
 * Meteor Client addon entrypoint.
 *
 * <p>Adds a single module, {@link LitematicaPrinterModule}, which places blocks
 * from the currently enabled Litematica schematic placement(s). It works in
 * single-player, LAN-open worlds, and on servers, and contains no anti-cheat
 * bypass of any kind.
 */
public class MeteorLitematicaPrinterAddon extends MeteorAddon {
    public static final Category CATEGORY =
        new Category("Litematica Printer", Items.SCAFFOLDING.getDefaultStack());

    @Override
    public void onRegisterCategories() {
        Modules.registerCategory(CATEGORY);
    }

    @Override
    public void onInitialize() {
        Modules.get().add(new LitematicaPrinterModule());
    }

    @Override
    public String getPackage() {
        return "io.github.nhathuynguyen19.meteorlitematicaprinter";
    }
}
