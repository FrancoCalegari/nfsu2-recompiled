#pragma once
#include <cstdint>
#ifdef __ANDROID__
#include <android/input.h>
#include <android/keycodes.h>
#include <android/log.h>
#else
enum : int32_t {
    AKEYCODE_BACK = 4,
    AKEYCODE_DPAD_UP = 19,
    AKEYCODE_DPAD_DOWN = 20,
    AKEYCODE_DPAD_LEFT = 21,
    AKEYCODE_DPAD_RIGHT = 22,
    AKEYCODE_DPAD_CENTER = 23,
    AKEYCODE_VOLUME_UP = 24,
    AKEYCODE_VOLUME_DOWN = 25,
    AKEYCODE_POWER = 26,
    AKEYCODE_MENU = 82,
    AKEYCODE_BUTTON_A = 96,
    AKEYCODE_BUTTON_B = 97,
    AKEYCODE_BUTTON_C = 98,
    AKEYCODE_BUTTON_X = 99,
    AKEYCODE_BUTTON_Y = 100,
    AKEYCODE_BUTTON_Z = 101,
    AKEYCODE_BUTTON_L1 = 102,
    AKEYCODE_BUTTON_R1 = 103,
    AKEYCODE_BUTTON_L2 = 104,
    AKEYCODE_BUTTON_R2 = 105,
    AKEYCODE_BUTTON_THUMBL = 106,
    AKEYCODE_BUTTON_THUMBR = 107,
    AKEYCODE_BUTTON_START = 108,
    AKEYCODE_BUTTON_SELECT = 109,
    AKEYCODE_BUTTON_MODE = 110,
    AKEYCODE_BUTTON_1 = 188,
    AKEYCODE_BUTTON_2 = 189,
    AKEYCODE_BUTTON_3 = 190,
    AKEYCODE_BUTTON_4 = 191,
    AKEYCODE_BUTTON_5 = 192,
    AKEYCODE_BUTTON_6 = 193,
    AKEYCODE_BUTTON_7 = 194,
    AKEYCODE_BUTTON_8 = 195,
    AKEYCODE_BUTTON_9 = 196,
    AKEYCODE_BUTTON_10 = 197,
    AKEYCODE_BUTTON_11 = 198,
    AKEYCODE_BUTTON_12 = 199,
    AKEYCODE_BUTTON_13 = 200,
    AKEYCODE_BUTTON_14 = 201,
    AKEYCODE_BUTTON_15 = 202,
    AKEYCODE_BUTTON_16 = 203,
};
enum : int32_t {
    AMOTION_EVENT_AXIS_X = 0,
    AMOTION_EVENT_AXIS_Y = 1,
    AMOTION_EVENT_AXIS_Z = 11,
    AMOTION_EVENT_AXIS_RX = 12,
    AMOTION_EVENT_AXIS_RY = 13,
    AMOTION_EVENT_AXIS_RZ = 14,
    AMOTION_EVENT_AXIS_HAT_X = 15,
    AMOTION_EVENT_AXIS_HAT_Y = 16,
    AMOTION_EVENT_AXIS_LTRIGGER = 17,
    AMOTION_EVENT_AXIS_RTRIGGER = 18,
    AMOTION_EVENT_AXIS_GAS = 22,
    AMOTION_EVENT_AXIS_BRAKE = 23,
};
#endif
#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <unordered_map>
#include <utility>
#include <vector>

// Raw pad state for the guest's DirectInput joystick (guest_input.inc): sticks
// and triggers in -1..1 / 0..1, buttons in the XInput-for-DirectInput order
// (A B X Y LB RB Back Start LS RS) and the d-pad as a hat.
struct GuestPadState {
    float leftX = 0, leftY = 0, rightX = 0, rightY = 0, leftTrigger = 0, rightTrigger = 0;
    uint32_t buttons = 0;
    int hatX = 0, hatY = 0;
};

// Action ordinals 0..26 must match Java GamepadConfig.Action 1:1.
enum class GamepadAction : uint8_t {
    SteerLeft = 0,
    SteerRight = 1,
    Throttle = 2,
    Brake = 3,
    Handbrake = 4,
    Nitro = 5,
    ShiftUp = 6,
    ShiftDown = 7,
    Camera = 8,
    LookBack = 9,
    Pause = 10,
    WorldMap = 11,
    ReadSms = 12,
    ResetCar = 13,
    EnterEvent = 14,
    RightStickLeft = 15,
    RightStickRight = 16,
    RightStickUp = 17,
    RightStickDown = 18,
    MenuUp = 19,
    MenuDown = 20,
    MenuLeft = 21,
    MenuRight = 22,
    MenuAccept = 23,
    MenuBack = 24,
    MenuAux1 = 25,
    MenuAux2 = 26,
    Count = 27
};

enum class InputBindingType : uint8_t { None = 0, Key = 1, Axis = 2 };
enum class GamepadMode : uint8_t { DirectInput = 0, KeyboardOnly = 1 };

struct InputBinding {
    InputBindingType type = InputBindingType::None;
    int32_t code = 0;
    int8_t direction = 1;
    float restValue = 0.f;

    static InputBinding key(int32_t keyCode) {
        return InputBinding{InputBindingType::Key, keyCode, 1, 0.f};
    }
    static InputBinding axis(int32_t axisCode, int8_t dir, float rest = 0.f) {
        return InputBinding{InputBindingType::Axis, axisCode, dir >= 0 ? int8_t(1) : int8_t(-1), rest};
    }
    bool operator==(const InputBinding& other) const {
        return type == other.type && code == other.code &&
               (type != InputBindingType::Axis || direction == other.direction);
    }
};

// Physical gamepads (Bluetooth or USB, e.g. GameSir X5 Lite). Translates dynamic
// per-action bindings into GuestPadState (DirectInput joystick) and/or DIK
// scan codes (menus, keyboard-only mode, and extra driving shortcuts).
class GamepadInput {
public:
    GamepadInput() { resetDefaults(); }

    void resetDefaults() {
        for (auto& list : bindings_) list.clear();
        auto add = [&](GamepadAction action, InputBinding binding) {
            bindings_[size_t(action)].push_back(binding);
        };
        // Driving
        add(GamepadAction::SteerLeft, InputBinding::axis(AMOTION_EVENT_AXIS_X, -1));
        add(GamepadAction::SteerLeft, InputBinding::axis(AMOTION_EVENT_AXIS_HAT_X, -1));
        add(GamepadAction::SteerLeft, InputBinding::key(AKEYCODE_DPAD_LEFT));

        add(GamepadAction::SteerRight, InputBinding::axis(AMOTION_EVENT_AXIS_X, 1));
        add(GamepadAction::SteerRight, InputBinding::axis(AMOTION_EVENT_AXIS_HAT_X, 1));
        add(GamepadAction::SteerRight, InputBinding::key(AKEYCODE_DPAD_RIGHT));

        add(GamepadAction::Throttle, InputBinding::key(AKEYCODE_BUTTON_R2));
        add(GamepadAction::Throttle, InputBinding::axis(AMOTION_EVENT_AXIS_RTRIGGER, 1));
        add(GamepadAction::Throttle, InputBinding::axis(AMOTION_EVENT_AXIS_GAS, 1));
        add(GamepadAction::Throttle, InputBinding::key(AKEYCODE_BUTTON_8));

        add(GamepadAction::Brake, InputBinding::key(AKEYCODE_BUTTON_L2));
        add(GamepadAction::Brake, InputBinding::axis(AMOTION_EVENT_AXIS_LTRIGGER, 1));
        add(GamepadAction::Brake, InputBinding::axis(AMOTION_EVENT_AXIS_BRAKE, 1));
        add(GamepadAction::Brake, InputBinding::key(AKEYCODE_BUTTON_7));

        add(GamepadAction::Handbrake, InputBinding::key(AKEYCODE_BUTTON_A));
        add(GamepadAction::Handbrake, InputBinding::key(AKEYCODE_BUTTON_1));
        add(GamepadAction::Handbrake, InputBinding::key(AKEYCODE_DPAD_CENTER));

        add(GamepadAction::Nitro, InputBinding::key(AKEYCODE_BUTTON_B));
        add(GamepadAction::Nitro, InputBinding::key(AKEYCODE_BUTTON_2));

        add(GamepadAction::Camera, InputBinding::key(AKEYCODE_BUTTON_X));
        add(GamepadAction::Camera, InputBinding::key(AKEYCODE_BUTTON_3));

        add(GamepadAction::LookBack, InputBinding::key(AKEYCODE_BUTTON_Y));
        add(GamepadAction::LookBack, InputBinding::key(AKEYCODE_BUTTON_4));

        add(GamepadAction::ShiftUp, InputBinding::key(AKEYCODE_BUTTON_R1));
        add(GamepadAction::ShiftUp, InputBinding::key(AKEYCODE_BUTTON_6));

        add(GamepadAction::ShiftDown, InputBinding::key(AKEYCODE_BUTTON_L1));
        add(GamepadAction::ShiftDown, InputBinding::key(AKEYCODE_BUTTON_5));

        add(GamepadAction::Pause, InputBinding::key(AKEYCODE_BUTTON_START));
        add(GamepadAction::Pause, InputBinding::key(AKEYCODE_BUTTON_10));
        add(GamepadAction::Pause, InputBinding::key(AKEYCODE_MENU));

        add(GamepadAction::WorldMap, InputBinding::key(AKEYCODE_BUTTON_SELECT));
        add(GamepadAction::WorldMap, InputBinding::key(AKEYCODE_BUTTON_9));
        add(GamepadAction::WorldMap, InputBinding::key(AKEYCODE_BACK));

        add(GamepadAction::ReadSms, InputBinding::key(AKEYCODE_BUTTON_THUMBL));
        add(GamepadAction::ReadSms, InputBinding::key(AKEYCODE_BUTTON_11));

        add(GamepadAction::ResetCar, InputBinding::key(AKEYCODE_BUTTON_THUMBR));
        add(GamepadAction::ResetCar, InputBinding::key(AKEYCODE_BUTTON_12));

        add(GamepadAction::EnterEvent, InputBinding::key(AKEYCODE_BUTTON_A));
        add(GamepadAction::EnterEvent, InputBinding::key(AKEYCODE_BUTTON_1));

        add(GamepadAction::RightStickLeft, InputBinding::axis(AMOTION_EVENT_AXIS_Z, -1));
        add(GamepadAction::RightStickRight, InputBinding::axis(AMOTION_EVENT_AXIS_Z, 1));
        add(GamepadAction::RightStickUp, InputBinding::axis(AMOTION_EVENT_AXIS_RZ, -1));
        add(GamepadAction::RightStickDown, InputBinding::axis(AMOTION_EVENT_AXIS_RZ, 1));

        // Menus
        add(GamepadAction::MenuUp, InputBinding::axis(AMOTION_EVENT_AXIS_Y, -1));
        add(GamepadAction::MenuUp, InputBinding::axis(AMOTION_EVENT_AXIS_HAT_Y, -1));
        add(GamepadAction::MenuUp, InputBinding::key(AKEYCODE_DPAD_UP));

        add(GamepadAction::MenuDown, InputBinding::axis(AMOTION_EVENT_AXIS_Y, 1));
        add(GamepadAction::MenuDown, InputBinding::axis(AMOTION_EVENT_AXIS_HAT_Y, 1));
        add(GamepadAction::MenuDown, InputBinding::key(AKEYCODE_DPAD_DOWN));

        add(GamepadAction::MenuLeft, InputBinding::axis(AMOTION_EVENT_AXIS_X, -1));
        add(GamepadAction::MenuLeft, InputBinding::axis(AMOTION_EVENT_AXIS_HAT_X, -1));
        add(GamepadAction::MenuLeft, InputBinding::key(AKEYCODE_DPAD_LEFT));

        add(GamepadAction::MenuRight, InputBinding::axis(AMOTION_EVENT_AXIS_X, 1));
        add(GamepadAction::MenuRight, InputBinding::axis(AMOTION_EVENT_AXIS_HAT_X, 1));
        add(GamepadAction::MenuRight, InputBinding::key(AKEYCODE_DPAD_RIGHT));

        add(GamepadAction::MenuAccept, InputBinding::key(AKEYCODE_BUTTON_A));
        add(GamepadAction::MenuAccept, InputBinding::key(AKEYCODE_BUTTON_START));
        add(GamepadAction::MenuAccept, InputBinding::key(AKEYCODE_DPAD_CENTER));
        add(GamepadAction::MenuAccept, InputBinding::key(AKEYCODE_BUTTON_1));
        add(GamepadAction::MenuAccept, InputBinding::key(AKEYCODE_BUTTON_10));

        add(GamepadAction::MenuBack, InputBinding::key(AKEYCODE_BUTTON_B));
        add(GamepadAction::MenuBack, InputBinding::key(AKEYCODE_BUTTON_SELECT));
        add(GamepadAction::MenuBack, InputBinding::key(AKEYCODE_BACK));
        add(GamepadAction::MenuBack, InputBinding::key(AKEYCODE_BUTTON_2));
        add(GamepadAction::MenuBack, InputBinding::key(AKEYCODE_BUTTON_9));

        add(GamepadAction::MenuAux1, InputBinding::key(AKEYCODE_BUTTON_X));
        add(GamepadAction::MenuAux1, InputBinding::key(AKEYCODE_BUTTON_3));

        add(GamepadAction::MenuAux2, InputBinding::key(AKEYCODE_BUTTON_Y));
        add(GamepadAction::MenuAux2, InputBinding::key(AKEYCODE_BUTTON_4));

        deadzone_ = 0.12f;
        mode_ = GamepadMode::DirectInput;
        rebuildWatchedAxes();
    }

    template <class SetKey>
    void configure(const std::vector<std::pair<GamepadAction, InputBinding>>& entries,
                   float deadzone,
                   GamepadMode mode,
                   SetKey&& setKey) {
        releaseAll(setKey);
        for (auto& list : bindings_) list.clear();
        for (const auto& entry : entries) {
            size_t idx = size_t(entry.first);
            if (idx < size_t(GamepadAction::Count) && entry.second.type != InputBindingType::None) {
                bindings_[idx].push_back(entry.second);
            }
        }
        deadzone_ = std::clamp(deadzone, 0.0f, 0.45f);
        mode_ = mode;
        rebuildWatchedAxes();
    }

    template <class SetKey>
    bool handleKey(int32_t code, bool down, bool driving, SetKey&& setKey) {
        bool bound = isKeyBound(code);
        if (!bound && isSystemOnlyKey(code)) return false;
        if (!bound && !isStandardGamepadKey(code)) return false;
        pressedKeys_[code] = down;
        apply(driving, setKey);
        return true;
    }

    template <class SetKey>
    void handleAxisValues(const std::pair<int32_t, float>* values, size_t count, bool driving, SetKey&& setKey) {
        for (size_t i = 0; i < count; ++i) {
            axisValues_[values[i].first] = values[i].second;
        }
        apply(driving, setKey);
    }

#ifdef __ANDROID__
    template <class SetKey>
    bool key(const AInputEvent* event, bool driving, SetKey&& setKey) {
        int32_t code = AKeyEvent_getKeyCode(event);
        int32_t action = AKeyEvent_getAction(event);
        if (action != AKEY_EVENT_ACTION_DOWN && action != AKEY_EVENT_ACTION_UP) {
            return isKeyBound(code) || isStandardGamepadKey(code);
        }
        bool down = (action == AKEY_EVENT_ACTION_DOWN);
        if (!handleKey(code, down, driving, setKey)) {
            if (isGamepad(event) && down && AKeyEvent_getRepeatCount(event) == 0) {
                __android_log_print(ANDROID_LOG_INFO, "NFSU2", "Gamepad key %d not mapped (device %d)",
                                    code, AInputEvent_getDeviceId(event));
            }
            return false;
        }
        return true;
    }

    template <class SetKey>
    bool motion(const AInputEvent* event, bool driving, SetKey&& setKey) {
        if (!(AInputEvent_getSource(event) & AINPUT_SOURCE_CLASS_JOYSTICK)) return false;
        for (int32_t axis : watchedAxes_) {
            axisValues_[axis] = AMotionEvent_getAxisValue(event, axis, 0);
        }
        apply(driving, setKey);
        return true;
    }

    static bool isGamepad(const AInputEvent* event) {
        int32_t source = AInputEvent_getSource(event);
        return (source & AINPUT_SOURCE_GAMEPAD) == AINPUT_SOURCE_GAMEPAD ||
               (source & AINPUT_SOURCE_JOYSTICK) == AINPUT_SOURCE_JOYSTICK;
    }
#endif

    // The game switched between menus and driving, or started/stopped reading
    // the pad as a joystick: remap whatever is held.
    template <class SetKey>
    void refresh(bool driving, SetKey&& setKey) {
        if (driving != driving_ || emulate_ != sentEmulation_ || mode_ != sentMode_) {
            apply(driving, setKey);
        }
    }

    template <class SetKey>
    void releaseAll(SetKey&& setKey) {
        pressedKeys_.clear();
        axisValues_.clear();
        for (unsigned scan = 0; scan < 256; ++scan) {
            if (sent_[scan]) {
                sent_[scan] = false;
                setKey(scan, false);
            }
        }
    }

    // false while the game reads the pad as a DirectInput joystick.
    void setKeyEmulation(bool emulate) { emulate_ = emulate; }
    GamepadMode mode() const { return mode_; }
    float deadzone() const { return deadzone_; }
    const std::vector<int32_t>& watchedAxes() const { return watchedAxes_; }

    GuestPadState padState() const {
        GuestPadState state;
        state.leftX = std::clamp(actionAnalog(GamepadAction::SteerRight) - actionAnalog(GamepadAction::SteerLeft), -1.f, 1.f);
        state.leftY = std::clamp(actionAnalog(GamepadAction::MenuDown) - actionAnalog(GamepadAction::MenuUp), -1.f, 1.f);
        state.rightX = std::clamp(actionAnalog(GamepadAction::RightStickRight) - actionAnalog(GamepadAction::RightStickLeft), -1.f, 1.f);
        state.rightY = std::clamp(actionAnalog(GamepadAction::RightStickDown) - actionAnalog(GamepadAction::RightStickUp), -1.f, 1.f);
        state.leftTrigger = actionAnalog(GamepadAction::Brake);
        state.rightTrigger = actionAnalog(GamepadAction::Throttle);

        static constexpr GamepadAction buttonActions[10] = {
            GamepadAction::Handbrake,  // 0: A
            GamepadAction::Nitro,      // 1: B
            GamepadAction::Camera,     // 2: X
            GamepadAction::LookBack,   // 3: Y
            GamepadAction::ShiftDown,  // 4: LB
            GamepadAction::ShiftUp,    // 5: RB
            GamepadAction::WorldMap,   // 6: Back / Select
            GamepadAction::Pause,      // 7: Start
            GamepadAction::ReadSms,    // 8: LS
            GamepadAction::ResetCar,   // 9: RS
        };
        for (unsigned i = 0; i < 10; ++i) {
            if (actionAnalog(buttonActions[i]) >= 0.4f) state.buttons |= (1u << i);
        }

        bool left = actionAnalog(GamepadAction::MenuLeft) >= 0.5f;
        bool right = actionAnalog(GamepadAction::MenuRight) >= 0.5f;
        bool up = actionAnalog(GamepadAction::MenuUp) >= 0.5f;
        bool down = actionAnalog(GamepadAction::MenuDown) >= 0.5f;
        state.hatX = left ? -1 : right ? 1 : 0;
        state.hatY = up ? -1 : down ? 1 : 0;
        return state;
    }

private:
    std::array<std::vector<InputBinding>, size_t(GamepadAction::Count)> bindings_{};
    std::unordered_map<int32_t, bool> pressedKeys_;
    std::unordered_map<int32_t, float> axisValues_;
    std::vector<int32_t> watchedAxes_;
    std::array<bool, 256> sent_{};
    float deadzone_ = 0.12f;
    GamepadMode mode_ = GamepadMode::DirectInput;
    GamepadMode sentMode_ = GamepadMode::DirectInput;
    bool driving_ = false;
    bool emulate_ = true;
    bool sentEmulation_ = true;

    void rebuildWatchedAxes() {
        watchedAxes_ = {
            AMOTION_EVENT_AXIS_X,
            AMOTION_EVENT_AXIS_Y,
            AMOTION_EVENT_AXIS_Z,
            AMOTION_EVENT_AXIS_RX,
            AMOTION_EVENT_AXIS_RY,
            AMOTION_EVENT_AXIS_RZ,
            AMOTION_EVENT_AXIS_HAT_X,
            AMOTION_EVENT_AXIS_HAT_Y,
            AMOTION_EVENT_AXIS_LTRIGGER,
            AMOTION_EVENT_AXIS_RTRIGGER,
            AMOTION_EVENT_AXIS_GAS,
            AMOTION_EVENT_AXIS_BRAKE,
        };
        for (const auto& list : bindings_) {
            for (const auto& b : list) {
                if (b.type == InputBindingType::Axis &&
                    std::find(watchedAxes_.begin(), watchedAxes_.end(), b.code) == watchedAxes_.end()) {
                    watchedAxes_.push_back(b.code);
                }
            }
        }
    }

    static bool isSystemOnlyKey(int32_t code) {
        return code == AKEYCODE_VOLUME_UP || code == AKEYCODE_VOLUME_DOWN || code == AKEYCODE_POWER;
    }

    static bool isStandardGamepadKey(int32_t code) {
        if (code >= AKEYCODE_BUTTON_A && code <= AKEYCODE_BUTTON_MODE) return true;
        if (code >= AKEYCODE_BUTTON_1 && code <= AKEYCODE_BUTTON_16) return true;
        switch (code) {
        case AKEYCODE_DPAD_UP:
        case AKEYCODE_DPAD_DOWN:
        case AKEYCODE_DPAD_LEFT:
        case AKEYCODE_DPAD_RIGHT:
        case AKEYCODE_DPAD_CENTER:
        case AKEYCODE_BACK:
        case AKEYCODE_MENU:
            return true;
        default:
            return false;
        }
    }

    bool isKeyBound(int32_t code) const {
        for (const auto& list : bindings_) {
            for (const auto& b : list) {
                if (b.type == InputBindingType::Key && b.code == code) return true;
            }
        }
        return false;
    }

    float evaluateBinding(const InputBinding& b) const {
        if (b.type == InputBindingType::Key) {
            auto it = pressedKeys_.find(b.code);
            return (it != pressedKeys_.end() && it->second) ? 1.0f : 0.0f;
        }
        if (b.type == InputBindingType::Axis) {
            auto it = axisValues_.find(b.code);
            float v = (it != axisValues_.end()) ? it->second : b.restValue;
            float raw = 0.0f;
            if (b.restValue < -0.5f && b.direction > 0) {
                raw = (v - b.restValue) / std::max(0.01f, 1.0f - b.restValue);
            } else if (b.restValue > 0.5f && b.direction < 0) {
                raw = (b.restValue - v) / std::max(0.01f, b.restValue + 1.0f);
            } else {
                raw = (v - b.restValue) * float(b.direction);
            }
            raw = std::clamp(raw, 0.0f, 1.0f);
            if (b.code == AMOTION_EVENT_AXIS_HAT_X || b.code == AMOTION_EVENT_AXIS_HAT_Y) {
                return raw >= 0.5f ? 1.0f : 0.0f;
            }
            if (raw <= deadzone_) return 0.0f;
            return std::min(1.0f, (raw - deadzone_) / std::max(0.05f, 1.0f - deadzone_));
        }
        return 0.0f;
    }

    float actionAnalog(GamepadAction action) const {
        float best = 0.0f;
        for (const auto& b : bindings_[size_t(action)]) {
            best = std::max(best, evaluateBinding(b));
        }
        return best;
    }

    bool actionActiveForScan(GamepadAction action, unsigned scan) const {
        float threshold = sent_[scan] ? 0.25f : 0.40f;
        for (const auto& b : bindings_[size_t(action)]) {
            if (b.type == InputBindingType::Key) {
                if (evaluateBinding(b) > 0.5f) return true;
            } else if (b.type == InputBindingType::Axis) {
                if (evaluateBinding(b) > threshold) return true;
            }
        }
        return false;
    }

    bool sharesPrimaryBinding(GamepadAction a, GamepadAction b) const {
        const auto& la = bindings_[size_t(a)];
        const auto& lb = bindings_[size_t(b)];
        if (la.empty() || lb.empty()) return false;
        return la.front() == lb.front();
    }

    template <class SetKey>
    void apply(bool driving, SetKey& setKey) {
        std::array<bool, 256> want{};
        bool useKeys = emulate_ || (mode_ == GamepadMode::KeyboardOnly);
        if (useKeys) {
            if (driving) {
                if (actionActiveForScan(GamepadAction::SteerLeft, 0xcb)) want[0xcb] = true;
                if (actionActiveForScan(GamepadAction::SteerRight, 0xcd)) want[0xcd] = true;
                if (actionActiveForScan(GamepadAction::Throttle, 0xc8)) want[0xc8] = true;
                if (actionActiveForScan(GamepadAction::Brake, 0xd0)) want[0xd0] = true;
                if (actionActiveForScan(GamepadAction::Handbrake, 0x39)) want[0x39] = true;
                if (actionActiveForScan(GamepadAction::EnterEvent, 0x1c)) want[0x1c] = true;
                if (actionActiveForScan(GamepadAction::Nitro, 0x38)) want[0x38] = true;
                if (actionActiveForScan(GamepadAction::Camera, 0x2e)) want[0x2e] = true;
                if (actionActiveForScan(GamepadAction::LookBack, 0x30)) want[0x30] = true;
                if (actionActiveForScan(GamepadAction::ShiftUp, 0x2a)) want[0x2a] = true;
                if (actionActiveForScan(GamepadAction::ShiftDown, 0x1d)) want[0x1d] = true;
                if (actionActiveForScan(GamepadAction::Pause, 0x01)) want[0x01] = true;
                if (actionActiveForScan(GamepadAction::WorldMap, 0x32)) want[0x32] = true;
                if (actionActiveForScan(GamepadAction::ReadSms, 0x0f)) want[0x0f] = true;
                if (actionActiveForScan(GamepadAction::ResetCar, 0x13)) want[0x13] = true;
            } else {
                if (actionActiveForScan(GamepadAction::MenuUp, 0xc8)) want[0xc8] = true;
                if (actionActiveForScan(GamepadAction::MenuDown, 0xd0)) want[0xd0] = true;
                if (actionActiveForScan(GamepadAction::MenuLeft, 0xcb)) want[0xcb] = true;
                if (actionActiveForScan(GamepadAction::MenuRight, 0xcd)) want[0xcd] = true;
                if (actionActiveForScan(GamepadAction::MenuAccept, 0x1c)) want[0x1c] = true;
                if (actionActiveForScan(GamepadAction::MenuBack, 0x01)) want[0x01] = true;
                if (actionActiveForScan(GamepadAction::MenuAux1, 0x39)) want[0x39] = true;
                if (actionActiveForScan(GamepadAction::MenuAux2, 0x2a)) want[0x2a] = true;
            }
        } else if (driving) {
            // Even when the DirectInput joystick is acquired, keyboard-only
            // free-roam shortcuts remain usable from the controller.
            if (actionActiveForScan(GamepadAction::WorldMap, 0x32)) want[0x32] = true;
            if (actionActiveForScan(GamepadAction::ReadSms, 0x0f)) want[0x0f] = true;
            if (actionActiveForScan(GamepadAction::ResetCar, 0x13)) want[0x13] = true;
            if (!sharesPrimaryBinding(GamepadAction::EnterEvent, GamepadAction::Handbrake) &&
                actionActiveForScan(GamepadAction::EnterEvent, 0x1c)) {
                want[0x1c] = true;
            }
        }
        driving_ = driving;
        sentEmulation_ = emulate_;
        sentMode_ = mode_;
        for (unsigned scan = 0; scan < 256; ++scan) {
            if (want[scan] != sent_[scan]) {
                sent_[scan] = want[scan];
                setKey(scan, want[scan]);
            }
        }
    }
};
