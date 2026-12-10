package dev.rosewood.rosestacker.gui;

import java.util.List;
import org.bukkit.Material;

 class GuiHelper {

    public static Material parseMaterial(String materialName) {
        Material material = Material.matchMaterial(materialName);
        if (material == null)
            return Material.BARRIER;
        return material;
    }

    public static class GuiStringHelper {

        private final List<String> message;

        public GuiStringHelper(List<String> message) {
            this.message = message;
        }

        public String getName() {
            return this.message.get(0);
        }

        public List<String> getLore() {
            if (this.message.size() == 1)
                return List.of();
            return this.message.subList(1, this.message.size());
        }

    }

}
