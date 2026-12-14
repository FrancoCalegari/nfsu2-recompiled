package com.nfsu2.androidevolved;

import android.content.Context;
import android.content.SharedPreferences;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.Build;
import org.json.JSONObject;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which Vulkan driver suits this phone's GPU, for the launcher's driver dialog and
 * automatic hardware tuning. Imported drivers are GPU-specific: Turnip (Mesa) only
 * runs on Adreno, PanVK (Mesa) only on Mali/Immortalis, and there is no replacement
 * driver for PowerVR or Samsung Xclipse.
 */
final class GpuAdvice {
    static final int VENDOR_QUALCOMM = 0x5143;
    static final int VENDOR_ARM = 0x13B5;
    static final int VENDOR_POWERVR = 0x1010;
    static final int VENDOR_SAMSUNG = 0x144D;

    private static final String[] WEAK_GPU_SOCS = {
        "MT6855", "MT6765", "MT6762", "MT6768", "MT6769", "MT6781", "MT6785", "MT6789",
        "MT6833", "MT6835", "MT6853", "T603", "T606", "T612", "T616", "T618", "T700",
        "UMS9230", "SC9863", "SM6115", "SM6125", "SM6225", "SM6375", "SM4350", "SM4450",
        "EXYNOS850", "S5E8535", "S5E8825"
    };

    private GpuAdvice() {}

    private static String fpHex() {
        return Integer.toHexString(Build.FINGERPRINT.hashCode());
    }

    static void saveProbeResult(Context context, JSONObject gpuReport, String driverId) {
        if (gpuReport == null || gpuReport.optBoolean("driverLoadFailed") || gpuReport.has("probeError")) return;
        try {
            JSONObject stored = new JSONObject();
            stored.put("gpu", gpuReport.optString("gpu", ""));
            stored.put("vendorId", gpuReport.optInt("vendorId", 0));
            stored.put("driverName", gpuReport.optString("driverName", ""));
            stored.put("bcTextures", gpuReport.optBoolean("bcTextures", true));
            stored.put("vertexFormatsMissing", gpuReport.optString("vertexFormatsMissing", ""));
            stored.put("compatible", gpuReport.optBoolean("compatible", true));
            stored.put("driverId", driverId == null ? "" : driverId);
            SharedPreferences.Editor edit = GameOptions.prefs(context).edit();
            String json = stored.toString();
            edit.putString("gpu_probe_" + fpHex(), json);
            if (driverId == null || driverId.isEmpty()) {
                edit.putString("gpu_probe_system_" + fpHex(), json);
            }
            edit.apply();
        } catch (Exception ignored) { }
    }

    static JSONObject cachedProbe(Context context) {
        String raw = GameOptions.prefs(context).getString("gpu_probe_" + fpHex(), null);
        if (raw == null) return null;
        try { return new JSONObject(raw); }
        catch (Exception ignored) { return null; }
    }

    static int cachedVendorId(Context context) {
        JSONObject probe = cachedProbe(context);
        return probe != null ? probe.optInt("vendorId", 0) : 0;
    }

    /** GL_RENDERER or cached Vulkan device name; cached per system build. */
    static String renderer(Context context) {
        SharedPreferences prefs = GameOptions.prefs(context);
        String sysRaw = prefs.getString("gpu_probe_system_" + fpHex(), null);
        if (sysRaw != null) {
            try {
                String vulkanGpu = new JSONObject(sysRaw).optString("gpu", "").trim();
                if (!vulkanGpu.isEmpty()) return vulkanGpu;
            } catch (Exception ignored) { }
        }
        String key = "gpu_renderer_" + fpHex();
        String cached = prefs.getString(key, null);
        if (cached != null) return cached;
        String name = "";
        try {
            EGLDisplay display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] version = new int[2];
            // No eglTerminate: the display is shared with the UI's renderer in this process.
            if (display != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display, version, 0, version, 1)) {
                int[] attributes = {EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                        EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE};
                EGLConfig[] configs = new EGLConfig[1];
                int[] count = new int[1];
                if (EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) {
                    EGLContext gl = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                            new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
                    EGLSurface surface = EGL14.eglCreatePbufferSurface(display, configs[0],
                            new int[] {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
                    EGLContext previousContext = EGL14.eglGetCurrentContext();
                    EGLSurface previousDraw = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW);
                    EGLSurface previousRead = EGL14.eglGetCurrentSurface(EGL14.EGL_READ);
                    if (gl != EGL14.EGL_NO_CONTEXT && surface != EGL14.EGL_NO_SURFACE
                            && EGL14.eglMakeCurrent(display, surface, surface, gl)) {
                        String value = GLES20.glGetString(GLES20.GL_RENDERER);
                        if (value != null) name = value.trim();
                        EGL14.eglMakeCurrent(display, previousDraw, previousRead, previousContext);
                    }
                    if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface);
                    if (gl != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, gl);
                }
            }
        } catch (RuntimeException ignored) {
            // No GPU name: the advice falls back to the system driver.
        }
        if (!name.isEmpty()) prefs.edit().putString(key, name).apply();
        return name;
    }

    enum Family { ADRENO_TURNIP, ADRENO_SYSTEM, MALI_VALHALL, MALI_OLDER, POWERVR, XCLIPSE, OTHER }

    static Family family(String renderer) {
        return family(renderer, 0);
    }

    static Family family(String renderer, int vendorId) {
        String gpu = renderer == null ? "" : renderer.toLowerCase(Locale.ROOT);
        Matcher adreno = Pattern.compile("adreno[^0-9]*([0-9]{3})").matcher(gpu);
        if (adreno.find()) {
            int model = Integer.parseInt(adreno.group(1));
            return model >= 610 && model < 800 ? Family.ADRENO_TURNIP : Family.ADRENO_SYSTEM;
        }
        Matcher mali = Pattern.compile("(?:mali|immortalis)-g([0-9]+)").matcher(gpu);
        if (mali.find()) {
            int model = Integer.parseInt(mali.group(1));
            // Valhall/5th Gen and newer: G57, G68, G77, G78 and every G3xx-G9xx (incl. Immortalis-G715/G720/G925).
            boolean valhall = model == 57 || model == 68 || model == 77 || model == 78 || model >= 300;
            return valhall ? Family.MALI_VALHALL : Family.MALI_OLDER;
        }
        if (gpu.contains("immortalis")) return Family.MALI_VALHALL;
        if (gpu.contains("mali")) return Family.MALI_OLDER;
        if (gpu.contains("powervr") || gpu.contains("img ") || gpu.contains("bxm") || gpu.contains("ge83")) return Family.POWERVR;
        if (gpu.contains("xclipse")) return Family.XCLIPSE;
        if (vendorId == VENDOR_QUALCOMM) return Family.ADRENO_SYSTEM;
        if (vendorId == VENDOR_ARM) return Family.MALI_VALHALL;
        if (vendorId == VENDOR_POWERVR) return Family.POWERVR;
        if (vendorId == VENDOR_SAMSUNG) return Family.XCLIPSE;
        return Family.OTHER;
    }

    /** Works across all Android versions (API 29+) using GPU name and optional SoC model. */
    static boolean isWeakGpu(String renderer, String socModel) {
        String gpu = renderer == null ? "" : renderer.toLowerCase(Locale.ROOT);
        if (gpu.contains("powervr") || gpu.contains("ge83") || gpu.contains("bxm") || gpu.contains("img ")) {
            return true;
        }
        Matcher adreno = Pattern.compile("adreno[^0-9]*([0-9]{3})").matcher(gpu);
        if (adreno.find()) {
            int model = Integer.parseInt(adreno.group(1));
            if (model < 620 || model == 702) return true;
        }
        if (gpu.contains("mali-t")) return true;
        Matcher mali = Pattern.compile("mali-g([0-9]+)(?:\\s*mc([0-9]+))?").matcher(gpu);
        if (mali.find()) {
            int model = Integer.parseInt(mali.group(1));
            int cores = mali.group(2) != null ? Integer.parseInt(mali.group(2)) : 0;
            if (model == 31 || model == 51 || model == 52 || model == 71 || model == 72) return true;
            if (model == 57 && cores <= 2) return true;
            if (model == 68 && cores > 0 && cores <= 2) return true;
        }
        String soc = socModel == null ? "" : socModel.toUpperCase(Locale.ROOT);
        if (!soc.isEmpty()) {
            for (String weak : WEAK_GPU_SOCS) {
                if (soc.contains(weak)) return true;
            }
        }
        return false;
    }

    /** One sentence in Spanish (the launchers translate it): which driver to use on this GPU. */
    static String advice(Family family) {
        switch (family) {
            case ADRENO_TURNIP:
                return "Recomendado para tu Snapdragon: Turnip (Mesa) para Adreno 6xx/7xx si el driver del sistema va lento o con errores gráficos. PanVK no sirve para Adreno.";
            case ADRENO_SYSTEM:
                return "Recomendado: el driver del sistema. Turnip para esta Adreno es experimental.";
            case MALI_VALHALL:
                return "Recomendado para tu GPU Mali/Immortalis: PanVK (Mesa) si el driver del sistema va lento o con errores gráficos. Turnip no sirve para Mali.";
            case MALI_OLDER:
                return "Recomendado: el driver del sistema. PanVK en Mali-G52/G72/G76 o más antiguas es experimental, y Turnip no sirve para Mali.";
            case POWERVR:
                return "Recomendado: el driver del sistema. No hay un driver alternativo estable para PowerVR; Turnip y PanVK no funcionan en esta GPU.";
            case XCLIPSE:
                return "Recomendado: el driver del sistema. Turnip y PanVK no funcionan en las GPU Xclipse de Samsung.";
            default:
                return "Recomendado: el driver del sistema.";
        }
    }

    static boolean mismatched(Family family, String driverName) {
        return mismatched(family, driverName, "", "");
    }

    /** True when the imported driver metadata/library targets another GPU family. */
    static boolean mismatched(Family family, String driverName, String libraryName, String description) {
        if (family == Family.OTHER) return false;
        String combined = ((driverName == null ? "" : driverName) + " "
                + (libraryName == null ? "" : libraryName) + " "
                + (description == null ? "" : description)).toLowerCase(Locale.ROOT);
        boolean turnip = combined.contains("turnip") || combined.contains("freedreno")
                || combined.contains("adreno") || combined.contains("qcom") || combined.contains("kgsl");
        boolean panvk = combined.contains("panvk") || combined.contains("panfrost")
                || combined.contains("mali") || combined.contains("immortalis");
        boolean adreno = family == Family.ADRENO_TURNIP || family == Family.ADRENO_SYSTEM;
        boolean maliGpu = family == Family.MALI_VALHALL || family == Family.MALI_OLDER;
        return (turnip && !adreno) || (panvk && !maliGpu);
    }
}
