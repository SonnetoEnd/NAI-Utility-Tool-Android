package com.sonneto.naitoolandroid;

import android.os.Binder;
import android.os.IBinder;
import android.os.Process;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.InputStreamReader;
import java.lang.reflect.Method;

/**
 * Runs in a separate app_process under su. The status bar service tracks this
 * process's Binder token, so death also releases our flags. Never use the
 * shared shell token or disable Home, Back, Recents or the power menu.
 */
public final class ShadeGuard {
    private static final String OWNER = "com.sonneto.naitoolandroid";
    private final IBinder token = new Binder();
    private final Object service;
    private final Method primary, secondary;
    private final int icons, shade;

    private static int flags(String... names) throws Exception {
        Class<?> manager = Class.forName("android.app.StatusBarManager");
        int result = 0;
        for (String name : names) result |= manager.getField(name).getInt(null);
        return result;
    }

    private ShadeGuard() throws Exception {
        Object binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, "statusbar");
        Class<?> api = Class.forName("com.android.internal.statusbar.IStatusBarService");
        service = Class.forName(api.getName() + "$Stub").getMethod("asInterface", IBinder.class)
                .invoke(null, binder);
        primary = api.getMethod("disable", int.class, IBinder.class, String.class);
        secondary = api.getMethod("disable2", int.class, IBinder.class, String.class);
        icons = flags("DISABLE_EXPAND", "DISABLE_NOTIFICATION_ICONS", "DISABLE_SYSTEM_INFO", "DISABLE_CLOCK");
        shade = flags("DISABLE2_QUICK_SETTINGS", "DISABLE2_SYSTEM_ICONS", "DISABLE2_NOTIFICATION_SHADE");
    }

    // The app writes one complete line and waits for our response before sending another.
    private static String receive(BufferedReader input) throws Exception {
        StructPollfd fd = new StructPollfd();
        fd.fd = FileDescriptor.in;
        fd.events = (short) OsConstants.POLLIN;
        if (Os.poll(new StructPollfd[]{fd}, 8000) <= 0) return null;
        return input.readLine();
    }

    private void run() throws Exception {
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
        System.out.println("ready");
        if (!"off".equals(receive(input))) return;
        try {
            primary.invoke(service, icons, token, OWNER);
            secondary.invoke(service, shade, token, OWNER);
            System.out.println("dark");
            while ("hold".equals(receive(input))) System.out.println("held");
        } finally {
            try {
                secondary.invoke(service, 0, token, OWNER);
            } finally {
                primary.invoke(service, 0, token, OWNER);
            }
        }
        System.out.println("restored");
    }

    public static void main(String[] args) {
        if (Process.myUid() != 0) return;
        try {
            new ShadeGuard().run();
        } catch (Exception | LinkageError unsupported) {
            System.out.println("unsupported");
        }
    }
}
