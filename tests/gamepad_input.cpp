#include "../android/app/src/main/cpp/gamepad_input.h"
#include <array>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <utility>
#include <vector>

static void require(bool ok, const char* message) {
    if (!ok) {
        std::fprintf(stderr, "FAIL: %s\n", message);
        std::exit(1);
    }
}

static bool approx(float a, float b, float eps = 0.02f) {
    return std::fabs(a - b) <= eps;
}

int main() {
    std::array<bool, 256> keys{};
    auto setKey = [&](unsigned scan, bool down) {
        require(scan < 256, "scan code in bounds");
        keys[scan] = down;
    };

    // 1. Default GameSir X5 Lite inputs
    {
        GamepadInput pad;
        pad.setKeyEmulation(true);
        // Digital membrane L2/R2
        require(pad.handleKey(AKEYCODE_BUTTON_R2, true, true, setKey), "R2 key consumed");
        require(keys[0xc8], "R2 drives throttle DIK_UP in key emulation");
        require(approx(pad.padState().rightTrigger, 1.0f), "R2 sets rightTrigger=1.0");

        require(pad.handleKey(AKEYCODE_BUTTON_R2, false, true, setKey), "R2 release consumed");
        require(!keys[0xc8], "R2 release clears DIK_UP");
        require(pad.handleKey(AKEYCODE_BUTTON_L2, true, true, setKey), "L2 key consumed");
        require(keys[0xd0], "L2 drives brake DIK_DOWN");
        require(approx(pad.padState().leftTrigger, 1.0f), "L2 sets leftTrigger=1.0");
        pad.handleKey(AKEYCODE_BUTTON_L2, false, true, setKey);

        // Hall Effect sticks (X/Y and Z/RZ)
        std::pair<int32_t, float> axes[] = {
            {AMOTION_EVENT_AXIS_X, -0.75f},
            {AMOTION_EVENT_AXIS_Z, 0.50f},
            {AMOTION_EVENT_AXIS_RZ, -1.0f},
        };
        pad.handleAxisValues(axes, 3, true, setKey);
        auto st = pad.padState();
        require(st.leftX < -0.6f, "Hall Effect AXIS_X steers left");
        require(st.rightX > 0.3f, "Hall Effect AXIS_Z moves right stick X");
        require(approx(st.rightY, -1.0f), "Hall Effect AXIS_RZ moves right stick Y");
        require(keys[0xcb] && !keys[0xcd], "Left steer activates DIK_LEFT");

        // All 10 GameSir X5 Lite buttons -> virtual pad bits 0..9
        const int32_t btns[10] = {
            AKEYCODE_BUTTON_A, AKEYCODE_BUTTON_B, AKEYCODE_BUTTON_X, AKEYCODE_BUTTON_Y,
            AKEYCODE_BUTTON_L1, AKEYCODE_BUTTON_R1, AKEYCODE_BUTTON_SELECT, AKEYCODE_BUTTON_START,
            AKEYCODE_BUTTON_THUMBL, AKEYCODE_BUTTON_THUMBR
        };
        for (unsigned i = 0; i < 10; ++i) {
            require(pad.handleKey(btns[i], true, true, setKey), "standard button consumed");
            require((pad.padState().buttons & (1u << i)) != 0, "button bit set in GuestPadState");
            pad.handleKey(btns[i], false, true, setKey);
        }

        // Hat switch & DPAD in menus
        std::pair<int32_t, float> hat[] = {{AMOTION_EVENT_AXIS_HAT_Y, -1.0f}};
        pad.handleAxisValues(hat, 1, false, setKey);
        require(keys[0xc8] && pad.padState().hatY == -1, "Hat up works in menu");
        pad.releaseAll(setKey);
        for (bool k : keys) require(!k, "releaseAll clears all keys");
    }

    // 2. Key-by-key remapping (Home / BUTTON_14) & unbound button consumption
    {
        GamepadInput pad;
        std::vector<std::pair<GamepadAction, InputBinding>> cfg = {
            {GamepadAction::Nitro, InputBinding::key(AKEYCODE_BUTTON_MODE)},
            {GamepadAction::Handbrake, InputBinding::key(AKEYCODE_BUTTON_14)},
        };
        pad.configure(cfg, 0.08f, GamepadMode::DirectInput, setKey);
        pad.setKeyEmulation(true);

        require(pad.handleKey(AKEYCODE_BUTTON_MODE, true, true, setKey), "BUTTON_MODE consumed");
        require(keys[0x38] && (pad.padState().buttons & (1u << 1)) != 0, "BUTTON_MODE triggers Nitro");
        require(pad.handleKey(AKEYCODE_BUTTON_14, true, true, setKey), "BUTTON_14 consumed");
        require(keys[0x39] && (pad.padState().buttons & (1u << 0)) != 0, "BUTTON_14 triggers Handbrake");

        // Unbound standard gamepad key must be consumed without triggering anything
        pad.handleKey(AKEYCODE_BUTTON_MODE, false, true, setKey);
        pad.handleKey(AKEYCODE_BUTTON_14, false, true, setKey);
        require(pad.handleKey(AKEYCODE_BUTTON_B, true, true, setKey), "unbound BUTTON_B still consumed");
        require(!keys[0x38] && !keys[0x01] && pad.padState().buttons == 0, "unbound BUTTON_B has no effect");

        pad.handleKey(AKEYCODE_BUTTON_B, false, true, setKey);

        // Volume keys must NOT be consumed when unbound
        require(!pad.handleKey(AKEYCODE_VOLUME_UP, true, true, setKey), "VOLUME_UP not consumed");
        require(!pad.handleKey(AKEYCODE_VOLUME_DOWN, true, true, setKey), "VOLUME_DOWN not consumed");
        pad.releaseAll(setKey);
        for (bool k : keys) require(!k, "test 2 releaseAll clears keys");
    }

    // 3. Custom axis remapping: trigger resting at -1.0, inverted axis, deadzone rescaling
    {
        GamepadInput pad;
        std::vector<std::pair<GamepadAction, InputBinding>> cfg = {
            {GamepadAction::Throttle, InputBinding::axis(AMOTION_EVENT_AXIS_GAS, 1, -1.0f)},
            {GamepadAction::SteerLeft, InputBinding::axis(AMOTION_EVENT_AXIS_Z, 1, 0.0f)},
            {GamepadAction::SteerRight, InputBinding::axis(AMOTION_EVENT_AXIS_Z, -1, 0.0f)},
        };
        pad.configure(cfg, 0.25f, GamepadMode::DirectInput, setKey);

        std::pair<int32_t, float> rest[] = {{AMOTION_EVENT_AXIS_GAS, -1.0f}, {AMOTION_EVENT_AXIS_Z, 0.10f}};
        pad.handleAxisValues(rest, 2, true, setKey);
        require(approx(pad.padState().rightTrigger, 0.0f), "rest=-1.0 trigger reads 0.0 at rest");
        require(approx(pad.padState().leftX, 0.0f), "deadzone 0.25 zeroes 0.10 deflection");

        std::pair<int32_t, float> mid[] = {{AMOTION_EVENT_AXIS_GAS, 0.0f}, {AMOTION_EVENT_AXIS_Z, 0.625f}};
        pad.handleAxisValues(mid, 2, true, setKey);
        // Gas raw = 0.5 -> (0.5 - 0.25) / 0.75 = 0.333
        require(approx(pad.padState().rightTrigger, 1.0f / 3.0f), "rest=-1.0 trigger midpoint rescales cleanly");
        // Z=+0.625 with SteerLeft dir=+1 -> (0.625 - 0.25) / 0.75 = 0.5 -> leftX = -0.5
        require(approx(pad.padState().leftX, -0.5f), "inverted steer axis maps +0.625 to leftX=-0.5");

        std::pair<int32_t, float> full[] = {{AMOTION_EVENT_AXIS_GAS, 1.0f}};
        pad.handleAxisValues(full, 1, true, setKey);
        require(approx(pad.padState().rightTrigger, 1.0f), "rest=-1.0 trigger reads 1.0 at +1.0");
        pad.releaseAll(setKey);
        for (bool k : keys) require(!k, "test 3 releaseAll clears keys");
    }

    // 4. DirectInput acquired: standard driving keys disabled, keyboard-only shortcuts still fire
    {
        GamepadInput pad;
        std::vector<std::pair<GamepadAction, InputBinding>> cfg = {
            {GamepadAction::Handbrake, InputBinding::key(AKEYCODE_BUTTON_A)},
            {GamepadAction::EnterEvent, InputBinding::key(AKEYCODE_BUTTON_13)},
            {GamepadAction::WorldMap, InputBinding::key(AKEYCODE_BUTTON_SELECT)},
            {GamepadAction::ReadSms, InputBinding::key(AKEYCODE_BUTTON_THUMBL)},
            {GamepadAction::ResetCar, InputBinding::key(AKEYCODE_BUTTON_THUMBR)},
        };
        pad.configure(cfg, 0.08f, GamepadMode::DirectInput, setKey);
        pad.setKeyEmulation(false);

        pad.handleKey(AKEYCODE_BUTTON_A, true, true, setKey);
        require(!keys[0x39] && !keys[0x1c], "DirectInput acquired suppresses standard Handbrake DIK_SPACE");
        require((pad.padState().buttons & 1u) != 0, "DirectInput padState still reflects Handbrake");

        pad.handleKey(AKEYCODE_BUTTON_SELECT, true, true, setKey);
        pad.handleKey(AKEYCODE_BUTTON_THUMBL, true, true, setKey);
        pad.handleKey(AKEYCODE_BUTTON_THUMBR, true, true, setKey);
        pad.handleKey(AKEYCODE_BUTTON_13, true, true, setKey);
        require(keys[0x32], "WorldMap DIK_M fires even with DirectInput acquired");
        require(keys[0x0f], "ReadSms DIK_TAB fires even with DirectInput acquired");
        require(keys[0x13], "ResetCar DIK_R fires even with DirectInput acquired");
        require(keys[0x1c], "Distinct EnterEvent DIK_RETURN fires with DirectInput acquired");
        pad.releaseAll(setKey);
    }

    // 5. KeyboardOnly mode: emits DIK keys even when setKeyEmulation(false)
    {
        GamepadInput pad;
        std::vector<std::pair<GamepadAction, InputBinding>> cfg = {
            {GamepadAction::Nitro, InputBinding::key(AKEYCODE_BUTTON_X)},
            {GamepadAction::MenuAccept, InputBinding::key(AKEYCODE_BUTTON_Y)},
        };
        pad.configure(cfg, 0.10f, GamepadMode::KeyboardOnly, setKey);
        pad.setKeyEmulation(false);

        pad.handleKey(AKEYCODE_BUTTON_X, true, true, setKey);
        require(keys[0x38], "KeyboardOnly mode emits DIK_LALT in driving even when joystick acquired");
        pad.refresh(false, setKey);
        require(!keys[0x38], "Switching driving -> menu clears driving keys");

        pad.handleKey(AKEYCODE_BUTTON_Y, true, false, setKey);
        require(keys[0x1c], "KeyboardOnly mode emits DIK_RETURN in menu");
        pad.releaseAll(setKey);
        for (bool k : keys) require(!k, "final releaseAll leaves zero stuck keys");
    }

    std::puts("GamepadInput passed: GameSir X5 Lite defaults, key/axis remapping, DirectInput shortcuts, KeyboardOnly, transitions");
    return 0;
}
