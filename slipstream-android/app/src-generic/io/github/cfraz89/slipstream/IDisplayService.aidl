package io.github.cfraz89.slipstream;

import android.os.ParcelFileDescriptor;
import android.view.Surface;

/** {@link DisplayService}, run by Shizuku with the shell user's privileges. */
interface IDisplayService {
    /** A trusted display of this size drawing into {@code surface}; returns its id, or -1. */
    int create(in Surface surface, int width, int height, int density) = 1;

    /** {@link Touch} actions, a pointer id per finger, in the display's pixels. */
    void touch(int action, int pointer, float x, float y) = 2;

    /** Start {@code component} ("pkg/.Activity", or a package) on the display. */
    void launch(String component) = 3;

    void release() = 4;


    /** The phone's Bluetooth address, which apps aren't given. */
    String bluetoothAddress() = 6;

    /** Grant {@code pkg} these runtime permissions. */
    void grant(String pkg, in String[] permissions) = 7;

    void enableBluetooth() = 8;

    /** The MAC address of network interface {@code iface}, or null. */
    String interfaceMac(String iface) = 9;

    /**
     * Switch the phone's WiFi over to {@code ssid}, with switching away locked while connected;
     * true once on it.
     */
    boolean joinPrimary(String ssid, String passphrase) = 10;

    /** Forget {@code ssid} (if not null) and unlock switching, so the phone goes back. */
    void leavePrimary(String ssid) = 11;

    /** The phone's wallpaper as it was set, uncropped; null for a live or default one. */
    ParcelFileDescriptor wallpaperOriginal() = 12;

    /**
     * Where the system would crop that original for a display this size, as left, top, right,
     * bottom; null where it can't say.
     */
    int[] wallpaperCrop(int width, int height) = 13;

    /** Part {@code part} (0 newest) of the phone's system log, open to read; null if none. */
    ParcelFileDescriptor systemLog(int part) = 17;

    /** An Android key code going down or up on the display, with KeyEvent meta state. */
    void key(int code, boolean down, int meta) = 18;

    /** Enables a notification listener ("pkg/class"), as its settings switch would. */
    void allowNotificationListener(String component) = 20;

    /** The phone's voice assistant, opened on the display rather than over the phone's screen. */
    void voice() = 21;

    /** The package of the app showing on the display, or null. */
    String topPackage() = 22;

    /** Starts an activity ("pkg/class") on the phone's own screen. */
    void launchOnPhone(String component) = 24;

    /**
     * The display a session left ({@link #detach}), drawing into {@code surface} again at this
     * size; returns its id, or -1 where there's none.
     */
    int resume(in Surface surface, int width, int height, int density) = 25;

    /** Off its surface but kept, apps and all, for the next session; released with the service. */
    void detach() = 26;

    /**
     * {@code component} started on the display as a launcher starts it, brought over from the
     * phone where it's running there already. Blocks.
     */
    void bringOver(String component) = 28;

    /** [launch], asking the app to leave on back: Slipstream's launcher, previewed, does. */
    void launchExitingOnBack(String component) = 29;

    /** Installs the APK without a prompt, then starts {@code reopen} ("pkg/class"); false if it can't start. */
    boolean install(in ParcelFileDescriptor apk, String reopen) = 33;

    /** A global setting as the shell reads it, including those Android 17 hides from apps. */
    String globalSetting(String name) = 34;

    /** Drops the device's link and reconnects it, keeping the bond; false where it can't. Blocks. */
    boolean reconnectDevice(String address) = 37;

    /** True where the system refuses the shell's injected touches and keys. */
    boolean inputBlocked() = 38;

    /** Whether anything listens on the TCP port, on any address. */
    boolean listening(int port) = 39;

    /** Sets {@code pkg}'s app op {@code op} to allow or ignore, leaving the app running. False on failure. */
    boolean setAppOp(String pkg, String op, boolean allowed) = 40;

    /** Force-stops {@code pkg}. */
    void forceStop(String pkg) = 47;

    /** Starts or stops the system log, in files of {@code fileKb}. */
    void setSystemLog(boolean on, int fileKb) = 48;

    /** Deletes the system log, carrying on with its settings. */
    void clearSystemLog() = 49;

    /** The system log's bytes. */
    long systemLogSize() = 50;

    /** Packages of the display's app tasks, top first; Slipstream's own are left out. */
    String[] recentApps() = 41;

    /**
     * Keeps tasks on the display within {@code apps} (left, top, right, bottom), except
     * {@code home} ("pkg/class"), which fills the display and takes focus only on top. Empty
     * {@code apps} gives apps the whole display. Going home opens each of {@code docked}
     * (packages) over it in its rect, four ints each in {@code docks}, until it is switched to.
     * A dock filling {@code apps} is placed as if fullscreen. Apps that show the system bars on the
     * whole display lay out clear of {@code navbar}; ones hiding them fill {@code immersive}, when
     * given, else {@code apps}.
     */
    void setBounds(in int[] apps, String home, in int[] docks, in String[] docked, in int[] navbar, in int[] immersive) = 42;

    /** Packages hiding the system bars, kept clear of home's. */
    String[] immersiveApps() = 44;

    /** Whether the top app fills the apps' bounds over home, rather than sitting docked beside it. */
    boolean coversHome() = 43;

    /** Keys go to docked {@code app}, or home if it's Slipstream; null for the top app. */
    void keysTo(String app) = 51;

    /** The phone's audio output as PCM16, to read until closed; null if it can't be captured. */
    ParcelFileDescriptor captureAudio(int sampleRate, int channels) = 52;

    /** Shizuku's teardown call. */
    void destroy() = 16777114;
}
