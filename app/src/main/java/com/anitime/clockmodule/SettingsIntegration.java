package com.anitime.clockmodule;

import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewTreeObserver;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Advertise ANITIME in both copies of the shared clock library and make ClockRegistry
 * resolve it after reboot, in the live lock screen / AoD clock and in ThemePicker.
 * The stock DEFAULT controller is reused as the backing view; our Face paints its sprites.
 */
final class SettingsIntegration {
    private static final String PROVIDER = "com.android.systemui.shared.clocks.DefaultClockProvider";
    private static final String REGISTRY = "com.android.systemui.shared.clocks.ClockRegistry";
    private static final String CLOCK_INFO = "com.android.systemui.shared.clocks.ClockRegistry$ClockInfo";
    private static final String PLUGIN_MANAGER = "com.android.systemui.plugins.PluginLifecycleManager";
    private static final String SETTINGS_KEY = "lock_screen_custom_clock_face";
    private static final String BINDING = "com.anitime.clockmodule.face";
    private static final Set<Method> hooks = new HashSet<>();
    private static boolean installed;

    private static Class<?> settingsClass;
    private static Class<?> axisStyleClass;
    private static Class<?> metadataClass;
    private static Class<?> themeClass;
    private static Class<?> clockInfoClass;
    private static Class<?> providerInterface;
    private static Constructor<?> configConstructor;
    private static Constructor<?> settingsConstructor;
    private static Method settingsCopy;
    private static Method getClockId;
    private static Method getSeedColor;
    private static Method getAxes;
    private static Object option;
    private static Object proxyProvider;
    private static WeakReference<Object> defaultProvider = new WeakReference<>(null);
    private static WeakReference<Context> appContext = new WeakReference<>(null);
    private static final List<WeakReference<Object>> registries = new CopyOnWriteArrayList<>();
    private static ContentObserver settingsObserver;
    private static final ThreadLocal<Boolean> refreshing = ThreadLocal.withInitial(() -> false);

    private SettingsIntegration() {}

    static synchronized void hook(ClassLoader loader, boolean picker) throws Exception {
        if (installed) return;
        Class<?> provider = Class.forName(PROVIDER, false, loader);
        Method list = provider.getDeclaredMethod("getClocks");
        Method config = providerMethod(provider, "getClockPickerConfig");
        Method factory = providerMethod(provider, "createClock");
        settingsClass = config.getParameterTypes()[0];
        String prefix = settingsClass.getName().substring(0, settingsClass.getName().lastIndexOf('.') + 1);
        axisStyleClass = Class.forName(prefix + "ClockAxisStyle", false, loader);
        metadataClass = Class.forName(prefix + "ClockMetadata", false, loader);
        themeClass = Class.forName(prefix + "ThemeConfig", false, loader);
        providerInterface = Class.forName(prefix + "ClockProvider", false, loader);
        clockInfoClass = Class.forName(CLOCK_INFO, false, loader);
        option = newMetadata(metadataClass);
        configConstructor = configConstructor(config.getReturnType());
        getClockId = settingsClass.getMethod("getClockId");
        getSeedColor = settingsClass.getMethod("getSeedColor");
        getAxes = settingsClass.getMethod("getAxes");
        settingsCopy = settingsClass.getMethod("copy", String.class, Integer.class, getAxes.getReturnType());
        settingsConstructor = settingsClass.getConstructor(String.class, Integer.class, getAxes.getReturnType());
        proxyProvider = Proxy.newProxyInstance(loader, new Class<?>[]{providerInterface}, new AniTimeProvider());

        // Install the consumers first. The list must never expose an unsupported style.
        XposedBridge.hookMethod(config, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                if (!HookEntry.CLOCK_ID.equals(idOf(param.args[0]))) return;
                Context context = contextOf(param.thisObject);
                Integer seed = seedOf(param.args[0]);
                if (seed == null) seed = seedFromSecure(context);
                param.setResult(newConfig(configConstructor, new HookEntry.Thumbnail(context, seed)));
            }
        });

        XposedBridge.hookMethod(factory, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                // Only the backing Flex controller needs the stock ID. In optimized builds
                // its support check can use an inlined copy of the original provider list.
                int last = param.args.length - 1;
                Object selected = param.args[last];
                Object id = idOf(selected);
                if (!HookEntry.CLOCK_ID.equals(id)) return;
                param.setObjectExtra(BINDING, selected);
                Context context = param.args.length > 1 && param.args[0] instanceof Context
                        ? (Context) param.args[0] : contextOf(param.thisObject);
                Integer seed = seedOf(selected);
                if (seed == null) seed = seedFromSecure(context);
                try {
                    param.args[last] = settingsCopy.invoke(selected, "DEFAULT", seed, getAxes.invoke(selected));
                } catch (ReflectiveOperationException ignored) {
                    // The unoptimized provider validates against the extended getClocks() list.
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                Object selected = param.getObjectExtra(BINDING);
                if (selected == null) return;
                param.args[param.args.length - 1] = selected;
                if (param.hasThrowable() || param.getResult() == null) return;
                try {
                    Object controller = param.getResult();
                    bindFace(XposedHelpers.callMethod(controller, "getLargeClock"), false, picker);
                    bindFace(XposedHelpers.callMethod(controller, "getSmallClock"), true, picker);
                } catch (Throwable error) {
                    HookEntry.log("Keeping native clock on unsupported controller: " + error);
                }
            }
        });

        XposedBridge.hookMethod(list, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable() || !(param.getResult() instanceof List)) return;
                List<?> original = (List<?>) param.getResult();
                if (original.contains(option)) return;
                List<Object> clocks = new ArrayList<>(original);
                clocks.add(option);
                param.setResult(clocks);
            }
        });

        installRegistryHooks(loader);
        installed = true;
        HookEntry.log("Registered " + HookEntry.CLOCK_ID + " in " + (picker ? "ThemePicker" : "SystemUI"));
    }

    private static void installRegistryHooks(ClassLoader loader) throws Exception {
        Class<?> registry = Class.forName(REGISTRY, false, loader);
        Method createById = registry.getDeclaredMethod("createClock", Context.class, String.class);
        XposedBridge.hookMethod(createById, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                if (!HookEntry.CLOCK_ID.equals(param.args[1])) return;
                Context context = (Context) param.args[0];
                Object controller = createAniTimeController(context, seedFromSecure(context), null);
                if (controller != null) param.setResult(controller);
            }
        });

        for (Method method : registry.getDeclaredMethods()) {
            if (!method.getName().equals("createClock") || method.isBridge()
                    || method.getParameterTypes().length != 2
                    || method.getParameterTypes()[0] != Context.class
                    || method.getParameterTypes()[1] != settingsClass) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    Object settings = param.args[1];
                    if (!HookEntry.CLOCK_ID.equals(idOf(settings))) return;
                    Context context = (Context) param.args[0];
                    Integer seed = seedOf(settings);
                    if (seed == null) seed = seedFromSecure(context);
                    Object controller = createAniTimeController(context, seed, settings);
                    if (controller != null) param.setResult(controller);
                }
            });
        }

        // SystemUI recreates ClockRegistry after every boot. Keep ANITIME in availableClocks
        // after the provider verification / settings reload removes or replaces entries.
        XC_MethodHook restore = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                try {
                    restore(param.thisObject);
                } catch (Throwable error) {
                    HookEntry.log("Cannot restore " + HookEntry.CLOCK_ID + ": " + error);
                }
            }
        };
        for (String name : new String[]{"verifyLoadedProviders", "registerListeners", "querySettings",
                "applySettings", "setSeedColor"}) {
            for (Method method : registry.getDeclaredMethods()) {
                if (method.getName().equals(name) && !Modifier.isStatic(method.getModifiers())) {
                    XposedBridge.hookMethod(method, restore);
                }
            }
        }
    }

    private static void restore(Object registry) throws Exception {
        Context context = null;
        try { context = (Context) XposedHelpers.getObjectField(registry, "context"); } catch (Throwable ignored) {}
        if (context != null) {
            appContext = new WeakReference<>(context);
            installObserver(context);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> available = (Map<String, Object>)
                XposedHelpers.getObjectField(registry, "availableClocks");
        if (available == null) return;
        Object info = available.get("DEFAULT");
        if (info != null) {
            Object backing = XposedHelpers.getObjectField(info, "provider");
            if (backing != null) defaultProvider = new WeakReference<>(backing);
        }
        if (!available.containsKey(HookEntry.CLOCK_ID)) {
            Constructor<?> ctor = clockInfoClass.getConstructor(metadataClass, providerInterface,
                    Class.forName(PLUGIN_MANAGER, false, registry.getClass().getClassLoader()));
            Object entry = ctor.newInstance(option, proxyProvider, null);
            available.put(HookEntry.CLOCK_ID, entry);
            HookEntry.log("Restored " + HookEntry.CLOCK_ID + " in availableClocks");
        }
        registries.add(new WeakReference<>(registry));
        if (refreshing.get()) return;
        Object current = XposedHelpers.callMethod(registry, "getCurrentClockId");
        if (HookEntry.CLOCK_ID.equals(current)) {
            refreshing.set(true);
            try {
                XposedHelpers.callMethod(registry, "triggerOnCurrentClockChanged");
            } catch (Throwable ignored) {
                // Not all builds expose the refresh method.
            } finally {
                refreshing.remove();
            }
        }
    }

    private static synchronized void installObserver(final Context context) {
        if (settingsObserver != null || context == null) return;
        try {
            Uri uri = Settings.Secure.getUriFor(SETTINGS_KEY);
            settingsObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override public void onChange(boolean selfChange, Uri changed) {
                    applySeed();
                }

                @Override public void onChange(boolean selfChange) {
                    applySeed();
                }

                private void applySeed() {
                    Integer seed = seedFromSecure(context);
                    HookEntry.applySeedColor(seed);
                    for (WeakReference<Object> ref : registries) {
                        Object registry = ref.get();
                        if (registry == null) continue;
                        try {
                            Object current = XposedHelpers.callMethod(registry, "getCurrentClockId");
                            if (HookEntry.CLOCK_ID.equals(current)) {
                                XposedHelpers.callMethod(registry, "triggerOnCurrentClockChanged");
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            };
            context.getContentResolver().registerContentObserver(uri, false, settingsObserver);
        } catch (Throwable error) {
            HookEntry.log("Cannot watch clock settings: " + error);
        }
    }

    /** Build our ANITIME face on top of the stock DEFAULT controller. */
    private static Object createAniTimeController(Context context, Integer seed, Object template) throws Exception {
        Object backing = defaultProvider.get();
        if (backing == null) return null;
        // DefaultClockProvider.createClock always merges axes via ClockAxisStyle.get(),
        // so the style must be non-null even when our sprites ignore font axes.
        Object axes = template == null ? null : getAxes.invoke(template);
        if (axes == null) axes = axisStyleClass.getConstructor(List.class).newInstance(Collections.emptyList());
        Object settings = template == null
                ? settingsConstructor.newInstance(HookEntry.CLOCK_ID, seed, axes)
                : settingsCopy.invoke(template, HookEntry.CLOCK_ID, seed, axes);
        Method create = backing.getClass().getMethod("createClock", Context.class, settingsClass);
        return create.invoke(backing, context, settings);
    }

    private static final class AniTimeProvider implements InvocationHandler {
        @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "getClocks":
                    return Collections.singletonList(option);
                case "getClockPickerConfig": {
                    Context context = appContext.get();
                    Integer seed = seedOf(args.length > 0 ? args[0] : null);
                    if (seed == null) seed = seedFromSecure(context);
                    return newConfig(configConstructor, new HookEntry.Thumbnail(context, seed));
                }
                case "createClock": {
                    Context context = args.length > 0 && args[0] instanceof Context
                            ? (Context) args[0] : appContext.get();
                    Object settings = args.length > 1 ? args[1] : null;
                    Integer seed = seedOf(settings);
                    if (seed == null) seed = seedFromSecure(context);
                    return createAniTimeController(context, seed, settings);
                }
                case "initialize":
                    return null;
                case "toString":
                    return "AniTimeClockProvider";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                default:
                    return null;
            }
        }
    }

    /** Returns the seedColor persisted by ThemePicker, or null for original colors. */
    static Integer seedFromSecure(Context context) {
        if (context == null) return null;
        try {
            String json = Settings.Secure.getString(context.getContentResolver(), SETTINGS_KEY);
            if (json == null) return null;
            JSONObject root = new JSONObject(json);
            if (!root.has("seedColor") || root.isNull("seedColor")) return null;
            return root.getInt("seedColor");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String idOf(Object settings) {
        try {
            return settings == null ? null : (String) getClockId.invoke(settings);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private static Integer seedOf(Object settings) {
        try {
            return settings == null ? null : (Integer) getSeedColor.invoke(settings);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private static Context contextOf(Object provider) {
        try {
            LayoutInflater inflater = (LayoutInflater) XposedHelpers.callMethod(provider, "getLayoutInflater");
            return inflater.getContext();
        } catch (Throwable ignored) {
            return appContext.get();
        }
    }

    private static Method providerMethod(Class<?> type, String name) throws NoSuchMethodException {
        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(name) && !method.isBridge() && !Modifier.isStatic(method.getModifiers())) {
                Class<?>[] params = method.getParameterTypes();
                if (params.length > 0 && params[params.length - 1].getName().endsWith(".ClockSettings")) {
                    return method;
                }
            }
        }
        throw new NoSuchMethodException(type.getName() + "." + name);
    }

    static Object newMetadata(Class<?> type) throws ReflectiveOperationException {
        try {
            return type.getConstructor(String.class, boolean.class, String.class)
                    .newInstance(HookEntry.CLOCK_ID, false, null);
        } catch (NoSuchMethodException older) {
            return type.getConstructor(String.class).newInstance(HookEntry.CLOCK_ID);
        }
    }

    static Constructor<?> configConstructor(Class<?> type) throws NoSuchMethodException {
        for (Constructor<?> constructor : type.getConstructors()) {
            Class<?>[] args = constructor.getParameterTypes();
            if (args.length == 7 && args[0] == String.class && args[1] == String.class
                    && args[2] == String.class && args[3] == Drawable.class && args[4] == boolean.class
                    && args[5] == List.class && !args[6].isPrimitive()) {
                return constructor;
            }
        }
        for (Constructor<?> constructor : type.getConstructors()) {
            Class<?>[] args = constructor.getParameterTypes();
            if (args.length == 5 && args[0] == String.class && args[3] == Drawable.class
                    && args[4] == boolean.class) {
                return constructor;
            }
        }
        return type.getConstructor(String.class, String.class, String.class, Drawable.class);
    }

    static Object newConfig(Constructor<?> constructor, Drawable thumbnail) throws ReflectiveOperationException {
        if (constructor.getParameterTypes().length == 4) {
            return constructor.newInstance(HookEntry.CLOCK_ID, "AniTime", "AniTime", thumbnail);
        }
        if (constructor.getParameterTypes().length == 5) {
            return constructor.newInstance(HookEntry.CLOCK_ID, "AniTime", "AniTime", thumbnail, true);
        }
        // No font axes or presets: no width slider, edit icon, or clock face sub-menu.
        return constructor.newInstance(HookEntry.CLOCK_ID, "AniTime", "AniTime", thumbnail,
                true, Collections.emptyList(), null);
    }

    private static final class Binding {
        final HookEntry.Face face;
        final WeakReference<View> target;
        int saveCount;
        boolean logged;
        Binding(View view, boolean small) {
            face = new HookEntry.Face(small);
            target = new WeakReference<>(view);
            HookEntry.track(face);
        }

        void themeChanged(Object theme) {
            Integer seed = null;
            try { seed = (Integer) XposedHelpers.callMethod(theme, "getSeedColor"); } catch (Throwable ignored) {}
            if (seed == null) seed = seedFromSecure(view() == null ? appContext.get() : view().getContext());
            HookEntry.log("Face seed=" + seed + " small=" + face.small);
            face.setColor(seed);
            View view = target.get();
            if (view != null) view.postInvalidate();
        }

        View view() { return target.get(); }
    }

    private static final XC_MethodHook COLOR = new XC_MethodHook() {
        @Override protected void afterHookedMethod(MethodHookParam param) {
            Binding binding = (Binding) XposedHelpers.getAdditionalInstanceField(param.thisObject, BINDING);
            if (binding != null && !param.hasThrowable()) binding.themeChanged(param.args[0]);
        }
    };

    private static final XC_MethodHook DRAW = new XC_MethodHook() {
        @Override protected void beforeHookedMethod(MethodHookParam param) {
            Binding binding = (Binding) XposedHelpers.getAdditionalInstanceField(param.thisObject, BINDING);
            if (binding == null || !binding.face.ready((View) param.thisObject)) return;
            // DigitalClockTextView also updates its measured bounds in onDraw. Let that
            // code run during size transitions without painting the original numerals.
            Canvas canvas = (Canvas) param.args[0];
            binding.saveCount = canvas.save();
            canvas.clipRect(0, 0, 0, 0);
        }

        @Override protected void afterHookedMethod(MethodHookParam param) {
            Binding binding = (Binding) XposedHelpers.getAdditionalInstanceField(param.thisObject, BINDING);
            if (binding == null || binding.saveCount == 0) return;
            Canvas canvas = (Canvas) param.args[0];
            canvas.restoreToCount(binding.saveCount);
            binding.saveCount = 0;
            if (!param.hasThrowable()) {
                if (!binding.logged) {
                    binding.logged = true;
                    HookEntry.log("Face draw active small=" + binding.face.small
                            + " view=" + param.thisObject.getClass().getSimpleName());
                }
                binding.face.draw((View) param.thisObject, canvas);
            }
        }
    };

    private static synchronized void hookOnce(Method method, XC_MethodHook callback) {
        if (hooks.contains(method)) return;
        XposedBridge.hookMethod(method, callback);
        hooks.add(method);
    }

    private static Method drawMethod(Class<?> type) throws NoSuchMethodException {
        // FlexClockTextView inherits onDraw from its library superclass.
        while (type != null && !type.getName().startsWith("android.")) {
            try {
                return type.getDeclaredMethod("onDraw", Canvas.class);
            } catch (NoSuchMethodException inherited) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchMethodException("No clock-specific onDraw");
    }

    private static void bindFace(Object controller, boolean small, boolean picker) throws Exception {
        View view = (View) XposedHelpers.callMethod(controller, "getView");
        Object events = XposedHelpers.callMethod(controller, "getEvents");
        Object theme = XposedHelpers.callMethod(controller, "getTheme");
        Binding binding = new Binding(view, small);
        binding.themeChanged(theme);
        hookOnce(events.getClass().getMethod("onThemeChanged", themeClass), COLOR);
        hookOnce(drawMethod(view.getClass()), DRAW);
        XposedHelpers.setAdditionalInstanceField(events, BINDING, binding);
        XposedHelpers.setAdditionalInstanceField(view, BINDING, binding);
        if (picker) view.addOnAttachStateChangeListener(new PaletteOnly());
    }

    /** Hide the optional tone slider only while this style is mounted in the preview. */
    private static final class PaletteOnly implements View.OnAttachStateChangeListener,
            ViewTreeObserver.OnGlobalLayoutListener {
        private View root;
        private int sliderId;
        private View slider;
        private int visibility;

        @Override public void onViewAttachedToWindow(View view) {
            root = view.getRootView();
            sliderId = root.getResources().getIdentifier("clock_color_slider", "id",
                    view.getContext().getPackageName());
            if (sliderId != 0) root.getViewTreeObserver().addOnGlobalLayoutListener(this);
        }

        @Override public void onGlobalLayout() {
            if (root == null || slider != null) return;
            slider = root.findViewById(sliderId);
            if (slider == null) return; // the sheet can be inflated after the preview
            stopWatching();
            visibility = slider.getVisibility();
            slider.setVisibility(View.GONE);
        }

        private void stopWatching() {
            if (root != null && root.getViewTreeObserver().isAlive()) {
                root.getViewTreeObserver().removeOnGlobalLayoutListener(this);
            }
            root = null;
        }

        @Override public void onViewDetachedFromWindow(View view) {
            stopWatching();
            if (slider != null) {
                slider.setVisibility(visibility);
                slider = null;
            }
        }
    }
}
