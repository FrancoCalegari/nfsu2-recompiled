package com.nfsu2.androidevolved;

import android.content.Context;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Per-action gamepad bindings, deadzone and mode configuration.
 * Persisted as an atomic JSON file in files/gamepad_config.json so both the launcher
 * process and the :game process read the exact same state, and also passed via Intent extras.
 */
final class GamepadConfig {
    static final int GAMESIR_VID = 0x3537;
    static final int GAMESIR_X5_LITE_PID = 0x1116;

    static final int MODE_DIRECT_INPUT = 0;
    static final int MODE_KEYBOARD = 1;

    static final String PRESET_GAMESIR_X5_LITE = "gamesir_x5_lite";
    static final String PRESET_STANDARD = "standard";
    static final String PRESET_SWITCH_ABXY = "switch_abxy";
    static final String PRESET_CUSTOM = "custom";

    private static final String FILE_NAME = "gamepad_config.json";

    /** Ordinals 0..26 must match C++ GamepadAction 1:1. */
    enum Action {
        STEER_LEFT("steer_left", "Girar izquierda", true, true),
        STEER_RIGHT("steer_right", "Girar derecha", true, true),
        THROTTLE("throttle", "Acelerar", true, true),
        BRAKE("brake", "Freno / Reversa", true, true),
        HANDBRAKE("handbrake", "Freno de mano", true, false),
        NITRO("nitro", "Nitro (N₂O)", true, false),
        SHIFT_UP("shift_up", "Subir marcha", true, false),
        SHIFT_DOWN("shift_down", "Bajar marcha", true, false),
        CAMERA("camera", "Cambiar cámara", true, false),
        LOOK_BACK("look_back", "Mirar atrás", true, false),
        PAUSE("pause", "Pausa", true, false),
        WORLD_MAP("world_map", "Mapa del mundo", true, false),
        READ_SMS("read_sms", "Leer SMS", true, false),
        RESET_CAR("reset_car", "Reiniciar coche", true, false),
        ENTER_EVENT("enter_event", "Entrar a evento / taller", true, false),
        RIGHT_STICK_LEFT("right_stick_left", "Cámara / Hidráulica ←", true, true),
        RIGHT_STICK_RIGHT("right_stick_right", "Cámara / Hidráulica →", true, true),
        RIGHT_STICK_UP("right_stick_up", "Cámara / Hidráulica ↑", true, true),
        RIGHT_STICK_DOWN("right_stick_down", "Cámara / Hidráulica ↓", true, true),
        MENU_UP("menu_up", "Menú arriba", false, true),
        MENU_DOWN("menu_down", "Menú abajo", false, true),
        MENU_LEFT("menu_left", "Menú izquierda", false, true),
        MENU_RIGHT("menu_right", "Menú derecha", false, true),
        MENU_ACCEPT("menu_accept", "Aceptar", false, false),
        MENU_BACK("menu_back", "Atrás / Cancelar", false, false),
        MENU_AUX1("menu_aux1", "Acción secundaria (X)", false, false),
        MENU_AUX2("menu_aux2", "Modificador (Y)", false, false);

        final String key;
        final String label;
        final boolean driving;
        final boolean analogCapable;

        Action(String key, String label, boolean driving, boolean analogCapable) {
            this.key = key;
            this.label = label;
            this.driving = driving;
            this.analogCapable = analogCapable;
        }

        static Action fromKey(String key) {
            for (Action a : values()) if (a.key.equals(key)) return a;
            return null;
        }
    }

    static final class Binding {
        static final int TYPE_NONE = 0;
        static final int TYPE_KEY = 1;
        static final int TYPE_AXIS = 2;

        final int type;
        final int code;
        final int direction;
        final float restValue;

        Binding(int type, int code, int direction, float restValue) {
            this.type = type;
            this.code = code;
            this.direction = direction >= 0 ? 1 : -1;
            this.restValue = restValue;
        }

        static Binding key(int keyCode) {
            return new Binding(TYPE_KEY, keyCode, 1, 0f);
        }

        static Binding axis(int axisCode, int direction, float restValue) {
            return new Binding(TYPE_AXIS, axisCode, direction >= 0 ? 1 : -1, restValue);
        }

        boolean sameInput(Binding other) {
            if (other == null || type != other.type || code != other.code) return false;
            return type != TYPE_AXIS || direction == other.direction;
        }

        String displayName() {
            if (type == TYPE_KEY) return keyName(code);
            if (type == TYPE_AXIS) return axisName(code, direction);
            return "Sin asignar";
        }

        JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("type", type);
            obj.put("code", code);
            obj.put("dir", direction);
            obj.put("rest", (double) restValue);
            return obj;
        }

        static Binding fromJson(JSONObject obj) {
            if (obj == null) return null;
            int type = obj.optInt("type", TYPE_NONE);
            if (type != TYPE_KEY && type != TYPE_AXIS) return null;
            int code = obj.optInt("code", 0);
            int dir = obj.optInt("dir", 1) >= 0 ? 1 : -1;
            float rest = (float) obj.optDouble("rest", 0.0);
            return new Binding(type, code, dir, rest);
        }
    }

    static final class NativePayload {
        final int[] actions;
        final int[] types;
        final int[] codes;
        final int[] dirs;
        final float[] restValues;
        final float deadzone;
        final int mode;

        NativePayload(int[] actions, int[] types, int[] codes, int[] dirs,
                      float[] restValues, float deadzone, int mode) {
            this.actions = actions;
            this.types = types;
            this.codes = codes;
            this.dirs = dirs;
            this.restValues = restValues;
            this.deadzone = deadzone;
            this.mode = mode;
        }
    }

    int mode = MODE_DIRECT_INPUT;
    float deadzone = 0.12f;
    boolean allowInternal = false;
    String presetName = PRESET_STANDARD;
    final Map<Action, List<Binding>> bindings = new EnumMap<>(Action.class);

    GamepadConfig() {
        for (Action a : Action.values()) bindings.put(a, new ArrayList<Binding>());
    }

    static boolean isGameSirX5Lite(InputDevice device) {
        if (device == null) return false;
        if (device.getVendorId() == GAMESIR_VID && device.getProductId() == GAMESIR_X5_LITE_PID) return true;
        String name = device.getName();
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("gamesir") && lower.contains("x5");
    }

    static boolean isAcceptedGamepad(InputDevice device, boolean allowInternal) {
        if (device == null || device.isVirtual()) return false;
        if (isGameSirX5Lite(device)) return true;
        if (!device.isExternal() && !allowInternal) return false;
        int sources = device.getSources();
        boolean buttons = (sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD;
        boolean stick = (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                && device.getMotionRange(MotionEvent.AXIS_X) != null
                && device.getMotionRange(MotionEvent.AXIS_Y) != null;
        boolean keys = (sources & InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
                && device.getKeyboardType() != InputDevice.KEYBOARD_TYPE_ALPHABETIC
                && device.hasKeys(KeyEvent.KEYCODE_BUTTON_A)[0];
        return buttons || stick || keys;
    }

    static InputDevice findPrimaryGamepad(boolean allowInternal) {
        InputDevice fallback = null;
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice device = InputDevice.getDevice(id);
            if (!isAcceptedGamepad(device, allowInternal)) continue;
            if (isGameSirX5Lite(device)) return device;
            if (fallback == null) fallback = device;
        }
        return fallback;
    }

    private void add(Action action, Binding binding) {
        bindings.get(action).add(binding);
    }

    void setSingle(Action action, Binding binding) {
        List<Binding> list = bindings.get(action);
        list.clear();
        if (binding != null && binding.type != Binding.TYPE_NONE) list.add(binding);
        presetName = PRESET_CUSTOM;
    }

    void clear(Action action) {
        bindings.get(action).clear();
        presetName = PRESET_CUSTOM;
    }

    Binding primary(Action action) {
        List<Binding> list = bindings.get(action);
        return list.isEmpty() ? null : list.get(0);
    }

    String describe(Action action) {
        List<Binding> list = bindings.get(action);
        if (list.isEmpty()) return "Sin asignar";
        if (list.size() == 1) return list.get(0).displayName();
        return list.get(0).displayName() + " (+" + (list.size() - 1) + ")";
    }

    List<Action> conflictsFor(Action target, Binding candidate) {
        List<Action> conflicts = new ArrayList<>();
        if (candidate == null || candidate.type == Binding.TYPE_NONE) return conflicts;
        for (Action other : Action.values()) {
            if (other == target || other.driving != target.driving) continue;
            Binding p = primary(other);
            if (p != null && p.sameInput(candidate)) conflicts.add(other);
        }
        return conflicts;
    }

    static GamepadConfig presetGameSirX5Lite() {
        GamepadConfig c = new GamepadConfig();
        c.presetName = PRESET_GAMESIR_X5_LITE;
        c.mode = MODE_DIRECT_INPUT;
        c.deadzone = 0.08f; // Hall Effect sticks allow tight deadzone

        c.add(Action.STEER_LEFT, Binding.axis(MotionEvent.AXIS_X, -1, 0f));
        c.add(Action.STEER_LEFT, Binding.axis(MotionEvent.AXIS_HAT_X, -1, 0f));
        c.add(Action.STEER_LEFT, Binding.key(KeyEvent.KEYCODE_DPAD_LEFT));

        c.add(Action.STEER_RIGHT, Binding.axis(MotionEvent.AXIS_X, 1, 0f));
        c.add(Action.STEER_RIGHT, Binding.axis(MotionEvent.AXIS_HAT_X, 1, 0f));
        c.add(Action.STEER_RIGHT, Binding.key(KeyEvent.KEYCODE_DPAD_RIGHT));

        // GameSir X5 Lite LT/RT are digital membrane switches sending BUTTON_L2 / BUTTON_R2.
        c.add(Action.THROTTLE, Binding.key(KeyEvent.KEYCODE_BUTTON_R2));
        c.add(Action.THROTTLE, Binding.axis(MotionEvent.AXIS_RTRIGGER, 1, 0f));
        c.add(Action.THROTTLE, Binding.axis(MotionEvent.AXIS_GAS, 1, 0f));

        c.add(Action.BRAKE, Binding.key(KeyEvent.KEYCODE_BUTTON_L2));
        c.add(Action.BRAKE, Binding.axis(MotionEvent.AXIS_LTRIGGER, 1, 0f));
        c.add(Action.BRAKE, Binding.axis(MotionEvent.AXIS_BRAKE, 1, 0f));

        c.add(Action.HANDBRAKE, Binding.key(KeyEvent.KEYCODE_BUTTON_A));
        c.add(Action.NITRO, Binding.key(KeyEvent.KEYCODE_BUTTON_B));
        c.add(Action.CAMERA, Binding.key(KeyEvent.KEYCODE_BUTTON_X));
        c.add(Action.LOOK_BACK, Binding.key(KeyEvent.KEYCODE_BUTTON_Y));
        c.add(Action.SHIFT_UP, Binding.key(KeyEvent.KEYCODE_BUTTON_R1));
        c.add(Action.SHIFT_DOWN, Binding.key(KeyEvent.KEYCODE_BUTTON_L1));
        c.add(Action.PAUSE, Binding.key(KeyEvent.KEYCODE_BUTTON_START));
        c.add(Action.WORLD_MAP, Binding.key(KeyEvent.KEYCODE_BUTTON_SELECT));
        c.add(Action.READ_SMS, Binding.key(KeyEvent.KEYCODE_BUTTON_THUMBL));
        c.add(Action.RESET_CAR, Binding.key(KeyEvent.KEYCODE_BUTTON_THUMBR));
        c.add(Action.ENTER_EVENT, Binding.key(KeyEvent.KEYCODE_BUTTON_A));

        c.add(Action.RIGHT_STICK_LEFT, Binding.axis(MotionEvent.AXIS_Z, -1, 0f));
        c.add(Action.RIGHT_STICK_RIGHT, Binding.axis(MotionEvent.AXIS_Z, 1, 0f));
        c.add(Action.RIGHT_STICK_UP, Binding.axis(MotionEvent.AXIS_RZ, -1, 0f));
        c.add(Action.RIGHT_STICK_DOWN, Binding.axis(MotionEvent.AXIS_RZ, 1, 0f));

        populateDefaultMenu(c, false);
        return c;
    }

    static GamepadConfig presetStandard() {
        GamepadConfig c = new GamepadConfig();
        c.presetName = PRESET_STANDARD;
        c.mode = MODE_DIRECT_INPUT;
        c.deadzone = 0.15f;

        c.add(Action.STEER_LEFT, Binding.axis(MotionEvent.AXIS_X, -1, 0f));
        c.add(Action.STEER_LEFT, Binding.axis(MotionEvent.AXIS_HAT_X, -1, 0f));
        c.add(Action.STEER_LEFT, Binding.key(KeyEvent.KEYCODE_DPAD_LEFT));

        c.add(Action.STEER_RIGHT, Binding.axis(MotionEvent.AXIS_X, 1, 0f));
        c.add(Action.STEER_RIGHT, Binding.axis(MotionEvent.AXIS_HAT_X, 1, 0f));
        c.add(Action.STEER_RIGHT, Binding.key(KeyEvent.KEYCODE_DPAD_RIGHT));

        c.add(Action.THROTTLE, Binding.axis(MotionEvent.AXIS_RTRIGGER, 1, 0f));
        c.add(Action.THROTTLE, Binding.axis(MotionEvent.AXIS_GAS, 1, 0f));
        c.add(Action.THROTTLE, Binding.key(KeyEvent.KEYCODE_BUTTON_R2));

        c.add(Action.BRAKE, Binding.axis(MotionEvent.AXIS_LTRIGGER, 1, 0f));
        c.add(Action.BRAKE, Binding.axis(MotionEvent.AXIS_BRAKE, 1, 0f));
        c.add(Action.BRAKE, Binding.key(KeyEvent.KEYCODE_BUTTON_L2));

        c.add(Action.HANDBRAKE, Binding.key(KeyEvent.KEYCODE_BUTTON_A));
        c.add(Action.NITRO, Binding.key(KeyEvent.KEYCODE_BUTTON_B));
        c.add(Action.CAMERA, Binding.key(KeyEvent.KEYCODE_BUTTON_X));
        c.add(Action.LOOK_BACK, Binding.key(KeyEvent.KEYCODE_BUTTON_Y));
        c.add(Action.SHIFT_UP, Binding.key(KeyEvent.KEYCODE_BUTTON_R1));
        c.add(Action.SHIFT_DOWN, Binding.key(KeyEvent.KEYCODE_BUTTON_L1));
        c.add(Action.PAUSE, Binding.key(KeyEvent.KEYCODE_BUTTON_START));
        c.add(Action.PAUSE, Binding.key(KeyEvent.KEYCODE_MENU));
        c.add(Action.WORLD_MAP, Binding.key(KeyEvent.KEYCODE_BUTTON_SELECT));
        c.add(Action.READ_SMS, Binding.key(KeyEvent.KEYCODE_BUTTON_THUMBL));
        c.add(Action.RESET_CAR, Binding.key(KeyEvent.KEYCODE_BUTTON_THUMBR));
        c.add(Action.ENTER_EVENT, Binding.key(KeyEvent.KEYCODE_BUTTON_A));

        c.add(Action.RIGHT_STICK_LEFT, Binding.axis(MotionEvent.AXIS_Z, -1, 0f));
        c.add(Action.RIGHT_STICK_RIGHT, Binding.axis(MotionEvent.AXIS_Z, 1, 0f));
        c.add(Action.RIGHT_STICK_UP, Binding.axis(MotionEvent.AXIS_RZ, -1, 0f));
        c.add(Action.RIGHT_STICK_DOWN, Binding.axis(MotionEvent.AXIS_RZ, 1, 0f));

        populateDefaultMenu(c, false);
        return c;
    }

    static GamepadConfig presetSwitchAbxy() {
        GamepadConfig c = presetGameSirX5Lite();
        c.presetName = PRESET_SWITCH_ABXY;
        c.bindings.get(Action.HANDBRAKE).clear();
        c.bindings.get(Action.NITRO).clear();
        c.bindings.get(Action.CAMERA).clear();
        c.bindings.get(Action.LOOK_BACK).clear();
        c.bindings.get(Action.ENTER_EVENT).clear();

        c.add(Action.HANDBRAKE, Binding.key(KeyEvent.KEYCODE_BUTTON_B));
        c.add(Action.NITRO, Binding.key(KeyEvent.KEYCODE_BUTTON_A));
        c.add(Action.CAMERA, Binding.key(KeyEvent.KEYCODE_BUTTON_Y));
        c.add(Action.LOOK_BACK, Binding.key(KeyEvent.KEYCODE_BUTTON_X));
        c.add(Action.ENTER_EVENT, Binding.key(KeyEvent.KEYCODE_BUTTON_B));

        populateDefaultMenu(c, true);
        return c;
    }

    private static void populateDefaultMenu(GamepadConfig c, boolean swapAbxy) {
        c.bindings.get(Action.MENU_UP).clear();
        c.bindings.get(Action.MENU_DOWN).clear();
        c.bindings.get(Action.MENU_LEFT).clear();
        c.bindings.get(Action.MENU_RIGHT).clear();
        c.bindings.get(Action.MENU_ACCEPT).clear();
        c.bindings.get(Action.MENU_BACK).clear();
        c.bindings.get(Action.MENU_AUX1).clear();
        c.bindings.get(Action.MENU_AUX2).clear();

        c.add(Action.MENU_UP, Binding.axis(MotionEvent.AXIS_Y, -1, 0f));
        c.add(Action.MENU_UP, Binding.axis(MotionEvent.AXIS_HAT_Y, -1, 0f));
        c.add(Action.MENU_UP, Binding.key(KeyEvent.KEYCODE_DPAD_UP));

        c.add(Action.MENU_DOWN, Binding.axis(MotionEvent.AXIS_Y, 1, 0f));
        c.add(Action.MENU_DOWN, Binding.axis(MotionEvent.AXIS_HAT_Y, 1, 0f));
        c.add(Action.MENU_DOWN, Binding.key(KeyEvent.KEYCODE_DPAD_DOWN));

        c.add(Action.MENU_LEFT, Binding.axis(MotionEvent.AXIS_X, -1, 0f));
        c.add(Action.MENU_LEFT, Binding.axis(MotionEvent.AXIS_HAT_X, -1, 0f));
        c.add(Action.MENU_LEFT, Binding.key(KeyEvent.KEYCODE_DPAD_LEFT));

        c.add(Action.MENU_RIGHT, Binding.axis(MotionEvent.AXIS_X, 1, 0f));
        c.add(Action.MENU_RIGHT, Binding.axis(MotionEvent.AXIS_HAT_X, 1, 0f));
        c.add(Action.MENU_RIGHT, Binding.key(KeyEvent.KEYCODE_DPAD_RIGHT));

        c.add(Action.MENU_ACCEPT, Binding.key(swapAbxy ? KeyEvent.KEYCODE_BUTTON_B : KeyEvent.KEYCODE_BUTTON_A));
        c.add(Action.MENU_ACCEPT, Binding.key(KeyEvent.KEYCODE_BUTTON_START));
        c.add(Action.MENU_ACCEPT, Binding.key(KeyEvent.KEYCODE_DPAD_CENTER));

        c.add(Action.MENU_BACK, Binding.key(swapAbxy ? KeyEvent.KEYCODE_BUTTON_A : KeyEvent.KEYCODE_BUTTON_B));
        c.add(Action.MENU_BACK, Binding.key(KeyEvent.KEYCODE_BUTTON_SELECT));
        c.add(Action.MENU_BACK, Binding.key(KeyEvent.KEYCODE_BACK));

        c.add(Action.MENU_AUX1, Binding.key(swapAbxy ? KeyEvent.KEYCODE_BUTTON_Y : KeyEvent.KEYCODE_BUTTON_X));
        c.add(Action.MENU_AUX2, Binding.key(swapAbxy ? KeyEvent.KEYCODE_BUTTON_X : KeyEvent.KEYCODE_BUTTON_Y));
    }

    String toJson() {
        try {
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("preset", presetName);
            root.put("mode", mode);
            root.put("deadzone", (double) deadzone);
            root.put("allowInternal", allowInternal);
            JSONObject map = new JSONObject();
            for (Action a : Action.values()) {
                JSONArray arr = new JSONArray();
                for (Binding b : bindings.get(a)) arr.put(b.toJson());
                map.put(a.key, arr);
            }
            root.put("bindings", map);
            return root.toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static GamepadConfig fromJson(String json) throws JSONException {
        JSONObject root = new JSONObject(json);
        GamepadConfig c = new GamepadConfig();
        c.presetName = root.optString("preset", PRESET_CUSTOM);
        int rawMode = root.optInt("mode", MODE_DIRECT_INPUT);
        c.mode = (rawMode == MODE_KEYBOARD) ? MODE_KEYBOARD : MODE_DIRECT_INPUT;
        c.deadzone = Math.max(0f, Math.min(0.45f, (float) root.optDouble("deadzone", 0.12)));
        c.allowInternal = root.optBoolean("allowInternal", false);
        JSONObject map = root.optJSONObject("bindings");
        if (map != null) {
            for (Action a : Action.values()) {
                JSONArray arr = map.optJSONArray(a.key);
                if (arr == null) continue;
                List<Binding> list = c.bindings.get(a);
                for (int i = 0; i < arr.length(); i++) {
                    Binding b = Binding.fromJson(arr.optJSONObject(i));
                    if (b != null) list.add(b);
                }
            }
        }
        return c;
    }

    private static File configFile(Context context) {
        return new File(context.getFilesDir(), FILE_NAME);
    }

    static GamepadConfig load(Context context) {
        File file = configFile(context);
        if (file.isFile()) {
            try (FileInputStream in = new FileInputStream(file)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
                return fromJson(new String(out.toByteArray(), StandardCharsets.UTF_8));
            } catch (Exception ignored) {
            }
        }
        InputDevice pad = findPrimaryGamepad(false);
        return isGameSirX5Lite(pad) ? presetGameSirX5Lite() : presetStandard();
    }

    static void save(Context context, GamepadConfig config) throws IOException {
        File target = configFile(context);
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("No se pudo crear " + parent);
        }
        File temp = new File(parent, FILE_NAME + ".tmp");
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(config.toJson().getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (target.exists() && !target.delete()) {
            throw new IOException("No se pudo reemplazar " + target);
        }
        if (!temp.renameTo(target)) {
            throw new IOException("No se pudo guardar " + target);
        }
    }

    NativePayload flattenForNative() {
        int total = 0;
        for (Action a : Action.values()) total += bindings.get(a).size();
        int[] actions = new int[total];
        int[] types = new int[total];
        int[] codes = new int[total];
        int[] dirs = new int[total];
        float[] restValues = new float[total];
        int idx = 0;
        for (Action a : Action.values()) {
            for (Binding b : bindings.get(a)) {
                actions[idx] = a.ordinal();
                types[idx] = b.type;
                codes[idx] = b.code;
                dirs[idx] = b.direction;
                restValues[idx] = b.restValue;
                idx++;
            }
        }
        return new NativePayload(actions, types, codes, dirs, restValues, deadzone, mode);
    }

    static String summaryForUi(Context context) {
        boolean saved = configFile(context).isFile();
        GamepadConfig c = load(context);
        InputDevice pad = findPrimaryGamepad(c.allowInternal);
        if (!saved && isGameSirX5Lite(pad)) {
            return "GameSir X5 Lite · " + Math.round(c.deadzone * 100f) + "%";
        }
        String presetLabel;
        if (PRESET_GAMESIR_X5_LITE.equals(c.presetName)) presetLabel = "GameSir X5 Lite";
        else if (PRESET_SWITCH_ABXY.equals(c.presetName)) presetLabel = "Switch ABXY";
        else if (PRESET_CUSTOM.equals(c.presetName)) presetLabel = "Personalizado";
        else presetLabel = "Estándar";
        String modeLabel = c.mode == MODE_KEYBOARD ? "Teclas" : "DirectInput";
        return presetLabel + " · " + modeLabel;
    }

    static String keyName(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_A: return "Botón A";
            case KeyEvent.KEYCODE_BUTTON_B: return "Botón B";
            case KeyEvent.KEYCODE_BUTTON_X: return "Botón X";
            case KeyEvent.KEYCODE_BUTTON_Y: return "Botón Y";
            case KeyEvent.KEYCODE_BUTTON_L1: return "LB (L1)";
            case KeyEvent.KEYCODE_BUTTON_R1: return "RB (R1)";
            case KeyEvent.KEYCODE_BUTTON_L2: return "LT (L2)";
            case KeyEvent.KEYCODE_BUTTON_R2: return "RT (R2)";
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return "L3 (Stick izq.)";
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return "R3 (Stick der.)";
            case KeyEvent.KEYCODE_BUTTON_SELECT: return "View / Select";
            case KeyEvent.KEYCODE_BUTTON_START: return "Menu / Start";
            case KeyEvent.KEYCODE_BUTTON_MODE: return "Home / Guide";
            case KeyEvent.KEYCODE_BUTTON_C: return "Botón C";
            case KeyEvent.KEYCODE_BUTTON_Z: return "Botón Z";
            case KeyEvent.KEYCODE_DPAD_UP: return "Cruceta ↑";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "Cruceta ↓";
            case KeyEvent.KEYCODE_DPAD_LEFT: return "Cruceta ←";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "Cruceta →";
            case KeyEvent.KEYCODE_DPAD_CENTER: return "Cruceta Centro";
            case KeyEvent.KEYCODE_BACK: return "Atrás (Back)";
            case KeyEvent.KEYCODE_MENU: return "Menú";
            default:
                if (code >= KeyEvent.KEYCODE_BUTTON_1 && code <= KeyEvent.KEYCODE_BUTTON_16) {
                    return "Botón " + (code - KeyEvent.KEYCODE_BUTTON_1 + 1);
                }
                String raw = KeyEvent.keyCodeToString(code);
                if (raw.startsWith("KEYCODE_")) raw = raw.substring(8);
                return raw + " (" + code + ")";
        }
    }

    static String axisName(int axis, int direction) {
        String sign = direction < 0 ? "−" : "+";
        switch (axis) {
            case MotionEvent.AXIS_X: return direction < 0 ? "Palanca Izq ←" : "Palanca Izq →";
            case MotionEvent.AXIS_Y: return direction < 0 ? "Palanca Izq ↑" : "Palanca Izq ↓";
            case MotionEvent.AXIS_Z: return direction < 0 ? "Palanca Der ←" : "Palanca Der →";
            case MotionEvent.AXIS_RZ: return direction < 0 ? "Palanca Der ↑" : "Palanca Der ↓";
            case MotionEvent.AXIS_RX: return "Eje RX (" + sign + ")";
            case MotionEvent.AXIS_RY: return "Eje RY (" + sign + ")";
            case MotionEvent.AXIS_HAT_X: return direction < 0 ? "Cruceta Hat ←" : "Cruceta Hat →";
            case MotionEvent.AXIS_HAT_Y: return direction < 0 ? "Cruceta Hat ↑" : "Cruceta Hat ↓";
            case MotionEvent.AXIS_LTRIGGER: return "Gatillo Izq (Eje)";
            case MotionEvent.AXIS_RTRIGGER: return "Gatillo Der (Eje)";
            case MotionEvent.AXIS_GAS: return "Eje Acelerador";
            case MotionEvent.AXIS_BRAKE: return "Eje Freno";
            default:
                return MotionEvent.axisToString(axis) + " (" + sign + ")";
        }
    }
}
