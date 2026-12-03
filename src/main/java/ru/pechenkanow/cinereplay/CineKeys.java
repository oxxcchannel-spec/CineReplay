package ru.pechenkanow.cinereplay;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

/**
 * Все клавиши мода (меняются в Настройки → Управление → CineReplay).
 */
public final class CineKeys {
    public static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(CineReplay.MOD_ID, "main"));

    // Запись
    public static KeyMapping TOGGLE_RECORD;
    public static KeyMapping PAUSE_RECORD;
    public static KeyMapping ADD_MARKER;
    public static KeyMapping OPEN_REPLAYS;

    // Реплей
    public static KeyMapping PLAY_PAUSE;
    public static KeyMapping SPEED_DOWN;
    public static KeyMapping SPEED_UP;
    public static KeyMapping SEEK_BACK;
    public static KeyMapping SEEK_FORWARD;
    public static KeyMapping OPEN_EDITOR;
    public static KeyMapping ADD_KEYFRAME;
    public static KeyMapping REMOVE_KEYFRAME;
    public static KeyMapping PLAY_PATH;
    public static KeyMapping ROLL_LEFT;
    public static KeyMapping ROLL_RIGHT;
    public static KeyMapping RESET_CAMERA;
    public static KeyMapping FOV_IN;
    public static KeyMapping FOV_OUT;
    public static KeyMapping SPECTATE_PLAYER;
    public static KeyMapping SPECTATE_TARGET;
    public static KeyMapping TELEPORT_TO_PLAYER;
    public static KeyMapping TOGGLE_HUD;

    private CineKeys() {
    }

    private static KeyMapping reg(String name, int key) {
        return KeyBindingHelper.registerKeyBinding(new KeyMapping("key.cinereplay." + name, InputConstants.Type.KEYSYM, key, CATEGORY));
    }

    public static void register() {
        TOGGLE_RECORD = reg("toggle_record", InputConstants.KEY_F9);
        PAUSE_RECORD = reg("pause_record", InputConstants.KEY_F10);
        ADD_MARKER = reg("add_marker", InputConstants.KEY_M);
        OPEN_REPLAYS = reg("open_replays", InputConstants.UNKNOWN.getValue());

        PLAY_PAUSE = reg("play_pause", InputConstants.KEY_I);
        SPEED_DOWN = reg("speed_down", InputConstants.KEY_LBRACKET);
        SPEED_UP = reg("speed_up", InputConstants.KEY_RBRACKET);
        SEEK_BACK = reg("seek_back", InputConstants.KEY_LEFT);
        SEEK_FORWARD = reg("seek_forward", InputConstants.KEY_RIGHT);
        OPEN_EDITOR = reg("open_editor", InputConstants.KEY_O);
        ADD_KEYFRAME = reg("add_keyframe", InputConstants.KEY_K);
        REMOVE_KEYFRAME = reg("remove_keyframe", InputConstants.KEY_DELETE);
        PLAY_PATH = reg("play_path", InputConstants.KEY_L);
        ROLL_LEFT = reg("roll_left", InputConstants.KEY_Z);
        ROLL_RIGHT = reg("roll_right", InputConstants.KEY_C);
        RESET_CAMERA = reg("reset_camera", InputConstants.KEY_X);
        FOV_IN = reg("fov_in", InputConstants.KEY_V);
        FOV_OUT = reg("fov_out", InputConstants.KEY_B);
        SPECTATE_PLAYER = reg("spectate_player", InputConstants.KEY_J);
        SPECTATE_TARGET = reg("spectate_target", InputConstants.KEY_U);
        TELEPORT_TO_PLAYER = reg("teleport_to_player", InputConstants.KEY_N);
        TOGGLE_HUD = reg("toggle_hud", InputConstants.KEY_H);
    }
}
