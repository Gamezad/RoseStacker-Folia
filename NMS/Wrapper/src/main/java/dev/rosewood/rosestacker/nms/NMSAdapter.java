package dev.rosewood.rosestacker.nms;

import dev.rosewood.rosegarden.utils.NMSUtil;
import org.bukkit.Bukkit;

public final class NMSAdapter {

    private static NMSHandler nmsHandler;

    static {
        try {
            String name = Bukkit.getServer().getClass().getPackage().getName();
            if (name.contains("R")) {
                name = name.substring(name.lastIndexOf('.') + 1);
            } else {
                int major = NMSUtil.getVersionNumber();
                int minor = NMSUtil.getMinorVersionNumber();
                if (major == 20 && (minor == 5 || minor == 6)) {
                    name = "v1_20_R4";
                } else if (major == 21 && minor < 2) {
                    name = "v1_21_R1";
                } else if (major == 21 && minor == 3) {
                    name = "v1_21_R2";
                } else if (major == 21 && minor == 4) {
                    name = "v1_21_R3";
                } else if (major == 21 && minor == 5) {
                    name = "v1_21_R4";
                } else if (major == 21 && (minor == 6 || minor == 7 || minor == 8)) {
                    name = "v1_21_R5";
                } else if (major == 21 && (minor == 9 || minor == 10)) {
                    name = "v1_21_R6";
                } else if (major == 21 && minor == 11) {
                    name = "v1_21_R7";
                } else if (major == 26 && minor == 1) {
                    name = "v26_1_R1";
                } else if (major == 26 && minor == 2) {
                    name = "v26_2_R1";
                } else if (major == 26 && minor == 3) {
                    name = "v26_3_R1";
                }
            }

            nmsHandler = (NMSHandler) Class.forName("dev.rosewood.rosestacker.nms." + name + ".NMSHandlerImpl").getConstructor().newInstance();
        } catch (Exception ignored) { }
    }

    public static boolean isValidVersion() {
        return nmsHandler != null;
    }

    public static NMSHandler getHandler() {
        return nmsHandler;
    }

}
