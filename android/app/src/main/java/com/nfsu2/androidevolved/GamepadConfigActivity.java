package com.nfsu2.androidevolved;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Interactive gamepad configuration screen: live controller tester, presets (prioritizing
 * GameSir X5 Lite), deadzone/mode settings, and key-by-key / axis-by-axis capture per action.
 */
public final class GamepadConfigActivity extends Activity {
    private static final int ACCENT = 0xFF8EE03A;
    private static final int[] STANDARD_AXES = {
        MotionEvent.AXIS_X, MotionEvent.AXIS_Y,
        MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
        MotionEvent.AXIS_RX, MotionEvent.AXIS_RY,
        MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y,
        MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER,
        MotionEvent.AXIS_GAS, MotionEvent.AXIS_BRAKE
    };

    private GamepadConfig config;
    private InputManager inputManager;
    private boolean showingDriving = true;

    // Views
    private TextView deviceTitle, deviceDetail, liveInputText, deadzoneLabel, modeValue;
    private ProgressBar liveInputBar;
    private CheckBox allowInternalCheck;
    private SeekBar deadzoneSeek;
    private Button drivingTab, menuTab;
    private LinearLayout actionsList;

    // Capture overlay views & state
    private FrameLayout captureOverlay;
    private TextView captureTitle, captureHint, captureDeviceStatus;
    private Button captureSkipButton;

    private GamepadConfig.Action capturingAction;
    private boolean wizardActive;
    private int wizardIndex;
    private final List<GamepadConfig.Action> wizardQueue = new ArrayList<>();
    private long captureStartMs;
    private long postCaptureIgnoreUntilMs;
    private int lastCapturedKeyCode;
    private final Map<Integer, Float> lastAxes = new HashMap<>();
    private final Map<Integer, Float> captureBaseline = new HashMap<>();

    private final InputManager.InputDeviceListener deviceListener = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int deviceId) { refreshDeviceInfo(); }
        @Override public void onInputDeviceRemoved(int deviceId) { refreshDeviceInfo(); }
        @Override public void onInputDeviceChanged(int deviceId) { refreshDeviceInfo(); }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);

        String passed = getIntent().getStringExtra("gamepadConfig");
        if (passed != null) {
            try { config = GamepadConfig.fromJson(passed); }
            catch (Exception ignored) { config = GamepadConfig.load(this); }
        } else {
            config = GamepadConfig.load(this);
        }

        inputManager = (InputManager) getSystemService(INPUT_SERVICE);
        setContentView(buildScreen());
        syncControlsFromConfig();
        refreshDeviceInfo();
        refreshActions();
    }

    @Override protected void onResume() {
        super.onResume();
        if (inputManager != null) inputManager.registerInputDeviceListener(deviceListener, null);
        refreshDeviceInfo();
    }

    @Override protected void onPause() {
        if (inputManager != null) inputManager.unregisterInputDeviceListener(deviceListener);
        super.onPause();
    }

    // ---- UI Construction -------------------------------------------------------------------------

    private View buildScreen() {
        FrameLayout root = new FrameLayout(this);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {0xFF060D08, 0xFF0B2210, 0xFF060D08}));

        LinearLayout columns = new LinearLayout(this);
        columns.setPadding(dp(20), dp(12), dp(20), dp(12));
        root.addView(columns, new FrameLayout.LayoutParams(-1, -1));

        // Left column: device info, live tester, settings, presets, save/cancel.
        ScrollView leftScroll = new ScrollView(this);
        leftScroll.setFillViewport(true);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        leftScroll.addView(left);
        columns.addView(leftScroll, new LinearLayout.LayoutParams(0, -1, 0.9f));

        left.addView(label("CONFIGURACIÓN DE MANDO", 16, Color.WHITE, true));
        TextView subtitle = label("Detecta tecla por tecla o elige un perfil", 12, 0x99FFFFFF, false);
        subtitle.setPadding(0, dp(2), 0, dp(8));
        left.addView(subtitle);

        // Device card
        LinearLayout deviceCard = card();
        deviceCard.addView(label("MANDO DETECTADO", 11, ACCENT, true));
        deviceTitle = label("", 14, Color.WHITE, true);
        deviceTitle.setPadding(0, dp(4), 0, dp(2));
        deviceDetail = label("", 12, 0xCCFFFFFF, false);
        deviceCard.addView(deviceTitle);
        deviceCard.addView(deviceDetail);
        left.addView(deviceCard, spacedParams(0));

        // Live tester card
        LinearLayout testerCard = card();
        testerCard.addView(label("PROBADOR EN VIVO", 11, ACCENT, true));
        liveInputText = label("Pulsa un botón o mueve un eje para probar", 13, Color.WHITE, false);
        liveInputText.setPadding(0, dp(4), 0, dp(6));
        liveInputBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        liveInputBar.setMax(100);
        liveInputBar.setProgress(0);
        testerCard.addView(liveInputText);
        testerCard.addView(liveInputBar, new LinearLayout.LayoutParams(-1, dp(8)));
        left.addView(testerCard, spacedParams(8));

        // Settings card
        LinearLayout settingsCard = card();
        settingsCard.addView(label("AJUSTES", 11, ACCENT, true));

        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setGravity(Gravity.CENTER_VERTICAL);
        modeRow.setPadding(dp(8), dp(8), dp(8), dp(8));
        GradientDrawable modeBg = new GradientDrawable();
        modeBg.setColor(0x168EE03A);
        modeBg.setCornerRadius(dp(8));
        modeRow.setBackground(modeBg);
        modeRow.setOnClickListener(v -> chooseMode());
        modeRow.addView(label("Modo", 13, Color.WHITE, false), new LinearLayout.LayoutParams(0, -2, 1f));
        modeValue = label("", 13, ACCENT, true);
        modeValue.setGravity(Gravity.END);
        modeRow.addView(modeValue, new LinearLayout.LayoutParams(0, -2, 1.4f));
        settingsCard.addView(modeRow, spacedParams(6));

        deadzoneLabel = label("", 13, Color.WHITE, false);
        deadzoneLabel.setPadding(0, dp(8), 0, dp(2));
        settingsCard.addView(deadzoneLabel);
        deadzoneSeek = new SeekBar(this);
        deadzoneSeek.setMax(40);
        deadzoneSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) config.deadzone = progress / 100f;
                deadzoneLabel.setText("Zona muerta de palancas: " + progress + "%");
            }
        });
        settingsCard.addView(deadzoneSeek);

        allowInternalCheck = new CheckBox(this);
        allowInternalCheck.setText("Incluir mandos integrados (consolas portátiles)");
        allowInternalCheck.setTextColor(0xDDFFFFFF);
        allowInternalCheck.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        allowInternalCheck.setOnCheckedChangeListener((btn, checked) -> {
            config.allowInternal = checked;
            refreshDeviceInfo();
        });
        settingsCard.addView(allowInternalCheck, spacedParams(4));
        left.addView(settingsCard, spacedParams(8));

        Button presetsBtn = actionButton("Cargar perfil predefinido", false);
        presetsBtn.setOnClickListener(v -> choosePreset());
        left.addView(presetsBtn, buttonParams(44, 8));

        Button saveBtn = actionButton("GUARDAR Y VOLVER", true);
        saveBtn.setOnClickListener(v -> saveAndFinish());
        left.addView(saveBtn, buttonParams(48, 8));

        Button cancelBtn = actionButton("Cancelar", false);
        cancelBtn.setOnClickListener(v -> { setResult(RESULT_CANCELED); finish(); });
        left.addView(cancelBtn, buttonParams(42, 6));

        // Right column: tabs, step-by-step wizard, scrollable actions list.
        LinearLayout right = card();
        LinearLayout.LayoutParams rightParams = new LinearLayout.LayoutParams(0, -1, 1.15f);
        rightParams.leftMargin = dp(18);
        columns.addView(right, rightParams);

        LinearLayout rightHeader = new LinearLayout(this);
        rightHeader.setGravity(Gravity.CENTER_VERTICAL);
        drivingTab = tabButton("Conducción", true);
        drivingTab.setOnClickListener(v -> switchTab(true));
        menuTab = tabButton("Menús", false);
        menuTab.setOnClickListener(v -> switchTab(false));
        Button wizardBtn = actionButton("Detectar paso a paso", false);
        wizardBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        wizardBtn.setPadding(dp(12), 0, dp(12), 0);
        wizardBtn.setOnClickListener(v -> startWizard());

        rightHeader.addView(drivingTab, new LinearLayout.LayoutParams(0, dp(38), 1f));
        LinearLayout.LayoutParams menuTabLp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        menuTabLp.leftMargin = dp(6);
        rightHeader.addView(menuTab, menuTabLp);
        LinearLayout.LayoutParams wizLp = new LinearLayout.LayoutParams(-2, dp(38));
        wizLp.leftMargin = dp(8);
        rightHeader.addView(wizardBtn, wizLp);
        right.addView(rightHeader);

        TextView listHint = label("Toca una acción para detectar su botón o eje. Usa ✕ para borrar.", 11, 0x88FFFFFF, false);
        listHint.setPadding(0, dp(6), 0, dp(4));
        right.addView(listHint);

        ScrollView rightScroll = new ScrollView(this);
        actionsList = new LinearLayout(this);
        actionsList.setOrientation(LinearLayout.VERTICAL);
        rightScroll.addView(actionsList);
        right.addView(rightScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Capture overlay
        captureOverlay = buildCaptureOverlay();
        captureOverlay.setVisibility(View.GONE);
        root.addView(captureOverlay, new FrameLayout.LayoutParams(-1, -1));

        return root;
    }

    private FrameLayout buildCaptureOverlay() {
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0xDC040A06);
        overlay.setClickable(true);

        LinearLayout box = card();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(28), dp(22), dp(28), dp(22));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(460), -2, Gravity.CENTER);
        overlay.addView(box, lp);

        captureTitle = label("", 18, Color.WHITE, true);
        captureTitle.setGravity(Gravity.CENTER);
        box.addView(captureTitle);

        captureHint = label("Pulsa cualquier botón o mueve una palanca/gatillo en tu mando…", 14, ACCENT, false);
        captureHint.setGravity(Gravity.CENTER);
        captureHint.setPadding(0, dp(10), 0, dp(8));
        box.addView(captureHint);

        captureDeviceStatus = label("", 12, 0xBBFFFFFF, false);
        captureDeviceStatus.setGravity(Gravity.CENTER);
        captureDeviceStatus.setPadding(0, 0, 0, dp(16));
        box.addView(captureDeviceStatus);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER);

        Button unbind = actionButton("Desasignar", false);
        unbind.setOnClickListener(v -> {
            if (capturingAction != null) {
                GamepadConfig.Action target = capturingAction;
                config.clear(target);
                finishCapture(true);
            }
        });
        captureSkipButton = actionButton("Saltar", false);
        captureSkipButton.setOnClickListener(v -> finishCapture(true));
        Button cancel = actionButton("Cancelar", false);
        cancel.setOnClickListener(v -> cancelAllCapture());

        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        b2.leftMargin = dp(8);
        LinearLayout.LayoutParams b3 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        b3.leftMargin = dp(8);
        buttons.addView(unbind, b1);
        buttons.addView(captureSkipButton, b2);
        buttons.addView(cancel, b3);
        box.addView(buttons, new LinearLayout.LayoutParams(-1, -2));

        return overlay;
    }

    // ---- Refresh & Options -----------------------------------------------------------------------

    private void syncControlsFromConfig() {
        modeValue.setText(config.mode == GamepadConfig.MODE_KEYBOARD
                ? "Teclas (DIK)  ›" : "DirectInput Analógico  ›");
        int dz = Math.round(config.deadzone * 100f);
        deadzoneSeek.setProgress(dz);
        deadzoneLabel.setText("Zona muerta de palancas: " + dz + "%");
        allowInternalCheck.setChecked(config.allowInternal);
    }

    private void refreshDeviceInfo() {
        InputDevice pad = GamepadConfig.findPrimaryGamepad(config.allowInternal);
        if (pad == null) {
            deviceTitle.setText("Ningún mando detectado");
            deviceTitle.setTextColor(0xFFFFC857);
            deviceDetail.setText("Conecta un mando USB-C o Bluetooth (ej. GameSir X5 Lite) para probar y asignar sus teclas.");
        } else if (GamepadConfig.isGameSirX5Lite(pad)) {
            deviceTitle.setText(pad.getName() + " · Compatible");
            deviceTitle.setTextColor(ACCENT);
            deviceDetail.setText(String.format(Locale.ROOT,
                    "VID:PID %04X:%04X · Palancas Hall Effect · Gatillos digitales L2/R2\nNota: el botón M es exclusivo de hardware.",
                    pad.getVendorId(), pad.getProductId()));
        } else {
            deviceTitle.setText(pad.getName());
            deviceTitle.setTextColor(ACCENT);
            deviceDetail.setText(String.format(Locale.ROOT,
                    "VID:PID %04X:%04X · %s",
                    pad.getVendorId(), pad.getProductId(),
                    pad.isExternal() ? "Externo" : "Integrado"));
        }
        if (captureDeviceStatus != null && capturingAction != null) {
            captureDeviceStatus.setText(pad == null
                    ? "Aviso: no hay mando conectado en este momento"
                    : "Escuchando a: " + pad.getName());
        }
    }

    private void switchTab(boolean driving) {
        showingDriving = driving;
        styleTab(drivingTab, driving);
        styleTab(menuTab, !driving);
        refreshActions();
    }

    private void refreshActions() {
        actionsList.removeAllViews();
        for (GamepadConfig.Action action : GamepadConfig.Action.values()) {
            if (action.driving != showingDriving) continue;
            actionsList.addView(buildActionRow(action));
        }
    }

    private View buildActionRow(GamepadConfig.Action action) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(8), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x168EE03A);
        bg.setCornerRadius(dp(10));
        row.setBackground(bg);
        row.setClickable(true);
        row.setOnClickListener(v -> startCapture(action, false));

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(label(action.label, 14, Color.WHITE, false));
        if (action.analogCapable) {
            labels.addView(label("Acepta botón o eje analógico", 10, 0x80FFFFFF, false));
        }
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1f));

        String desc = config.describe(action);
        boolean assigned = !config.bindings.get(action).isEmpty();
        TextView value = label(desc, 13, assigned ? ACCENT : 0x77FFFFFF, true);
        value.setGravity(Gravity.END);
        value.setPadding(dp(8), 0, dp(8), 0);
        row.addView(value, new LinearLayout.LayoutParams(0, -2, 0.95f));

        Button clearBtn = new Button(this);
        clearBtn.setText("✕");
        clearBtn.setTextColor(0xCCFFFFFF);
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        clearBtn.setPadding(0, 0, 0, 0);
        GradientDrawable clearBg = new GradientDrawable();
        clearBg.setColor(0x22FFFFFF);
        clearBg.setCornerRadius(dp(8));
        clearBtn.setBackground(clearBg);
        clearBtn.setStateListAnimator(null);
        clearBtn.setOnClickListener(v -> {
            config.clear(action);
            refreshActions();
        });
        row.addView(clearBtn, new LinearLayout.LayoutParams(dp(34), dp(34)));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(5);
        row.setLayoutParams(lp);
        return row;
    }

    private void chooseMode() {
        String[] labels = {
            "DirectInput Analógico (recomendado · dirección y gatillos progresivos)",
            "Emulación por Teclas DIK (compatibilidad para mandos no estándar)"
        };
        int selected = config.mode == GamepadConfig.MODE_KEYBOARD ? 1 : 0;
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Modo de mando")
                .setSingleChoiceItems(labels, selected, (d, which) -> {
                    config.mode = (which == 1) ? GamepadConfig.MODE_KEYBOARD : GamepadConfig.MODE_DIRECT_INPUT;
                    syncControlsFromConfig();
                    d.dismiss();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void choosePreset() {
        String[] names = {
            "GameSir X5 Lite (Xbox / Android · recomendado)",
            "Mando estándar (Xbox / Bluetooth genérico)",
            "ABXY invertido (estilo Switch)"
        };
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Cargar perfil predefinido")
                .setItems(names, (d, which) -> {
                    boolean keepInternal = config.allowInternal;
                    if (which == 0) config = GamepadConfig.presetGameSirX5Lite();
                    else if (which == 1) config = GamepadConfig.presetStandard();
                    else config = GamepadConfig.presetSwitchAbxy();
                    config.allowInternal = keepInternal;
                    syncControlsFromConfig();
                    refreshActions();
                    Toast.makeText(this, "Perfil aplicado", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void saveAndFinish() {
        try {
            GamepadConfig.save(this, config);
            Intent result = new Intent().putExtra("gamepadConfig", config.toJson());
            setResult(RESULT_OK, result);
            finish();
        } catch (IOException error) {
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Error al guardar")
                    .setMessage(error.getMessage())
                    .setPositiveButton("Aceptar", null)
                    .show();
        }
    }

    // ---- Capture Flow ----------------------------------------------------------------------------

    private void startWizard() {
        wizardQueue.clear();
        for (GamepadConfig.Action a : GamepadConfig.Action.values()) {
            if (a.driving == showingDriving) wizardQueue.add(a);
        }
        if (wizardQueue.isEmpty()) return;
        wizardActive = true;
        wizardIndex = 0;
        startCapture(wizardQueue.get(0), true);
    }

    private void startCapture(GamepadConfig.Action action, boolean fromWizard) {
        wizardActive = fromWizard;
        capturingAction = action;
        captureStartMs = SystemClock.uptimeMillis();
        captureBaseline.clear();
        captureBaseline.putAll(lastAxes);

        if (wizardActive) {
            captureTitle.setText(String.format(Locale.ROOT, "Paso %d de %d · %s",
                    wizardIndex + 1, wizardQueue.size(), action.label));
            captureSkipButton.setVisibility(View.VISIBLE);
        } else {
            captureTitle.setText("Asignando: " + action.label);
            captureSkipButton.setVisibility(View.GONE);
        }
        captureHint.setText(action.analogCapable
                ? "Pulsa un botón o mueve una palanca / gatillo…"
                : "Pulsa cualquier botón del mando…");
        refreshDeviceInfo();
        captureOverlay.setVisibility(View.VISIBLE);
    }

    private void finishCapture(boolean advanceWizard) {
        capturingAction = null;
        captureOverlay.setVisibility(View.GONE);
        refreshActions();
        if (advanceWizard && wizardActive) {
            wizardIndex++;
            if (wizardIndex < wizardQueue.size()) {
                startCapture(wizardQueue.get(wizardIndex), true);
            } else {
                wizardActive = false;
                Toast.makeText(this, "Detección paso a paso completada", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void cancelAllCapture() {
        capturingAction = null;
        wizardActive = false;
        captureOverlay.setVisibility(View.GONE);
    }

    private void acceptCapturedBinding(GamepadConfig.Action target, GamepadConfig.Binding binding) {
        List<GamepadConfig.Action> conflicts = config.conflictsFor(target, binding);
        if (conflicts.isEmpty()) {
            config.setSingle(target, binding);
            finishCapture(true);
            return;
        }
        capturingAction = null;
        captureOverlay.setVisibility(View.GONE);
        StringBuilder names = new StringBuilder();
        for (GamepadConfig.Action c : conflicts) {
            if (names.length() > 0) names.append(", ");
            names.append(c.label);
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Entrada ya asignada")
                .setMessage(binding.displayName() + " ya está asignado a: " + names + ".\n¿Qué deseas hacer?")
                .setPositiveButton("Reemplazar", (d, w) -> {
                    for (GamepadConfig.Action c : conflicts) config.clear(c);
                    config.setSingle(target, binding);
                    finishCapture(true);
                })
                .setNeutralButton("Compartir", (d, w) -> {
                    config.setSingle(target, binding);
                    finishCapture(true);
                })
                .setNegativeButton("Reintentar", (d, w) -> startCapture(target, wizardActive))
                .setOnCancelListener(d -> cancelAllCapture())
                .show();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        int action = event.getAction();
        boolean systemKey = code == KeyEvent.KEYCODE_VOLUME_UP
                || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_POWER
                || code == KeyEvent.KEYCODE_MUTE
                || code == KeyEvent.KEYCODE_UNKNOWN;

        if (!systemKey && (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP)) {
            updateLiveKey(code, action == KeyEvent.ACTION_DOWN);
        }

        if (capturingAction != null) {
            if (systemKey) return super.dispatchKeyEvent(event);
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0
                    && SystemClock.uptimeMillis() - captureStartMs >= 120) {
                lastCapturedKeyCode = code;
                postCaptureIgnoreUntilMs = SystemClock.uptimeMillis() + 300;
                acceptCapturedBinding(capturingAction, GamepadConfig.Binding.key(code));
            }
            return true;
        }

        if (SystemClock.uptimeMillis() < postCaptureIgnoreUntilMs && code == lastCapturedKeyCode) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if ((event.getSource() & InputDevice.SOURCE_CLASS_JOYSTICK) != 0) {
            List<Integer> axes = collectAxes(event.getDevice());
            int bestAxis = -1;
            float bestDelta = 0f;
            float bestVal = 0f;
            float bestRest = 0f;

            int liveAxis = -1;
            float liveAbs = 0f;
            float liveVal = 0f;

            for (int axis : axes) {
                float val = event.getAxisValue(axis);
                lastAxes.put(axis, val);
                if (Math.abs(val) > liveAbs) {
                    liveAbs = Math.abs(val);
                    liveAxis = axis;
                    liveVal = val;
                }
                if (capturingAction != null) {
                    Float baseObj = captureBaseline.get(axis);
                    float rest = baseObj != null ? baseObj : 0f;
                    float delta = val - rest;
                    if (Math.abs(delta) > Math.abs(bestDelta)) {
                        bestDelta = delta;
                        bestAxis = axis;
                        bestVal = val;
                        bestRest = rest;
                    }
                }
            }

            if (liveAxis >= 0 && liveAbs > 0.20f) {
                updateLiveAxis(liveAxis, liveVal);
            }

            if (capturingAction != null && bestAxis >= 0
                    && SystemClock.uptimeMillis() - captureStartMs >= 120) {
                boolean restCentered = Math.abs(bestRest) <= 0.25f;
                boolean triggered = Math.abs(bestDelta) > 0.55f && (!restCentered || Math.abs(bestVal) > 0.45f);
                if (triggered) {
                    float cleanRest = Math.abs(bestRest) > 0.5f ? Math.signum(bestRest) : 0f;
                    postCaptureIgnoreUntilMs = SystemClock.uptimeMillis() + 300;
                    acceptCapturedBinding(capturingAction,
                            GamepadConfig.Binding.axis(bestAxis, bestDelta > 0 ? 1 : -1, cleanRest));
                    return true;
                }
            }
            if (capturingAction != null) return true;
        }
        return super.dispatchGenericMotionEvent(event);
    }

    private List<Integer> collectAxes(InputDevice device) {
        List<Integer> axes = new ArrayList<>();
        for (int a : STANDARD_AXES) axes.add(a);
        if (device != null) {
            for (InputDevice.MotionRange range : device.getMotionRanges()) {
                int a = range.getAxis();
                if (!axes.contains(a)) axes.add(a);
            }
        }
        return axes;
    }

    private void updateLiveKey(int code, boolean down) {
        if (down) {
            liveInputText.setText(String.format(Locale.ROOT, "Botón: %s (code %d)",
                    GamepadConfig.keyName(code), code));
            liveInputBar.setProgress(100);
        } else {
            liveInputText.setText(String.format(Locale.ROOT, "Soltado: %s", GamepadConfig.keyName(code)));
            liveInputBar.setProgress(0);
        }
    }

    private void updateLiveAxis(int axis, float val) {
        int dir = val >= 0 ? 1 : -1;
        liveInputText.setText(String.format(Locale.ROOT, "Eje: %s (%.2f)",
                GamepadConfig.axisName(axis, dir), val));
        liveInputBar.setProgress(Math.min(100, Math.round(Math.abs(val) * 100f)));
    }

    // ---- Widgets ---------------------------------------------------------------------------------

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xCC0E1A12);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0x448EE03A);
        card.setBackground(bg);
        return card;
    }

    private Button tabButton(String text, boolean active) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setStateListAnimator(null);
        styleTab(b, active);
        return b;
    }

    private void styleTab(Button b, boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        if (active) {
            bg.setColor(0x338EE03A);
            bg.setStroke(dp(1), ACCENT);
            b.setTextColor(ACCENT);
        } else {
            bg.setColor(0x18FFFFFF);
            bg.setStroke(dp(1), 0x33FFFFFF);
            b.setTextColor(0xCCFFFFFF);
        }
        b.setBackground(bg);
    }

    private Button actionButton(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(primary ? 0xFF0A1C05 : Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, primary ? 15 : 13);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = primary
                ? new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] {0xFFB8F25A, 0xFF3FB82A})
                : new GradientDrawable();
        if (!primary) {
            bg.setColor(0x22FFFFFF);
            bg.setStroke(dp(1), 0x55FFFFFF);
        }
        bg.setCornerRadius(dp(12));
        b.setBackground(bg);
        b.setStateListAnimator(null);
        return b;
    }

    private TextView label(String text, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout.LayoutParams spacedParams(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private LinearLayout.LayoutParams buttonParams(int heightDp, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(heightDp));
        lp.topMargin = dp(topDp);
        return lp;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
