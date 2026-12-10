package ir.vpnhotspot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class HotspotService extends Service implements Gateway.Log {

    private static final String TAG = "VpnHotspot";
    private static final String CHANNEL_ID = "vpnhotspot";
    private static final int NOTIFICATION_ID = 411;

    public static final String ACTION_START = "ir.vpnhotspot.action.START";
    public static final String ACTION_STOP = "ir.vpnhotspot.action.STOP";
    public static final String EXTRA_AP = "ap";
    public static final String EXTRA_VPN = "vpn";
    public static final String EXTRA_DNS = "dns";

    private static final StringBuilder LOG_BUFFER = new StringBuilder();
    private static volatile boolean active = false;
    private static volatile String lastError = null;
    private static volatile String summary = "";
    private static volatile String phase = "idle";

    private final AtomicBoolean busy = new AtomicBoolean(false);
    private final AtomicBoolean tornDown = new AtomicBoolean(true);

    private ExecutorService worker;
    private ConnectivityManager connectivityManager;
    private NotificationManager notificationManager;
    private volatile RootShell root;
    private volatile DnsForwarder dns;
    private volatile Gateway.State state;
    private volatile Network vpnNetwork;
    private volatile String ap;
    private volatile String vpn;
    private volatile String dnsSpec;
    private Thread watchdog;

    public static boolean isActive() {
        return active;
    }

    public static String lastError() {
        return lastError;
    }

    public static String summary() {
        return summary;
    }

    public static String phase() {
        return phase;
    }

    public static String logText() {
        synchronized (LOG_BUFFER) {
            return LOG_BUFFER.toString();
        }
    }

    public static void clearLog() {
        synchronized (LOG_BUFFER) {
            LOG_BUFFER.setLength(0);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        worker = Executors.newSingleThreadExecutor();
        connectivityManager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        notificationManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            phase = "stopping";
            startForegroundSafely(buildNotification(getString(R.string.stopping)));
            if (worker != null) {
                worker.execute(this::stopSharing);
            }
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        ap = intent.getStringExtra(EXTRA_AP);
        vpn = intent.getStringExtra(EXTRA_VPN);
        dnsSpec = intent.getStringExtra(EXTRA_DNS);
        if (ap == null || vpn == null) {
            lastError = "اینترفیس‌ها انتخاب نشده‌اند.";
            stopSelf();
            return START_NOT_STICKY;
        }
        phase = "starting";
        startForegroundSafely(buildNotification(getString(R.string.starting)));
        if (worker != null) {
            worker.execute(this::startSharing);
        }
        return START_NOT_STICKY;
    }

    private void startSharing() {
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        try {
            clearLog();
            active = false;
            lastError = null;
            summary = "";
            tornDown.set(false);
            cleanupRuntime(false);
            log("شروع راه‌اندازی…");
            log("Root را بررسی می‌کنم…");

            RootShell shell = RootShell.mountRoot();
            if (shell == null) {
                throw new Exception("دسترسی Root در دسترس نیست. Magisk/KernelSU را بررسی کن.");
            }
            root = shell;

            Network network = findVpnNetwork();
            if (network == null) {
                throw new Exception("VPN فعالی پیدا نشد. اول VPN را وصل کن.");
            }
            if (ap.equals(vpn)) {
                throw new Exception("اینترفیس هات‌اسپات و VPN نباید یکی باشند.");
            }
            LinkProperties vpnProperties = connectivityManager.getLinkProperties(network);
            String activeVpnInterface = vpnProperties == null ? null : vpnProperties.getInterfaceName();
            if (activeVpnInterface != null && !activeVpnInterface.equals(vpn)) {
                throw new Exception("اینترفیس انتخاب‌شده (" + vpn + ") با VPN فعال ("
                        + activeVpnInterface + ") یکی نیست.");
            }
            if (activeVpnInterface == null && !Interfaces.looksLikeVpn(vpn)) {
                throw new Exception("نام اینترفیس VPN قابل تأیید نیست: " + vpn);
            }
            vpnNetwork = network;
            List<String> upstreams = resolveUpstreams(network);
            log("DNS بالادستی: " + upstreams);

            Gateway.cleanup(shell);
            Gateway.State newState = Gateway.start(shell, ap, vpn, upstreams, this::log);
            state = newState;

            // Deliberately do NOT bind the whole process to the VPN network:
            // the DNS listener's replies must be able to reach the hotspot
            // subnet. Only the upstream query sockets are bound to the VPN
            // source address and forced through the tunnel by a /32 route.
            DnsForwarder forwarder = new DnsForwarder(newState.apIp, newState.vpnIp,
                    newState.upstreams, this::log);
            forwarder.start();
            dns = forwarder;

            active = true;
            phase = "active";
            summary = newState.apCidr + "  ←  " + newState.vpn + " (" + newState.vpnIp + ")";
            log("اشتراک فعال شد: " + summary);
            updateNotification(getString(R.string.notification_active));
            startWatchdog();
        } catch (Exception e) {
            lastError = messageOf(e);
            log("خطا: " + lastError);
            active = false;
            phase = "error";
            cleanupRuntime(true);
            tornDown.set(true);
            updateNotification("خطا: " + lastError);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        } finally {
            busy.set(false);
        }
    }

    private void stopSharing() {
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        try {
            phase = "stopping";
            log("توقف و پاک‌سازی…");
            active = false;
            if (root == null) {
                root = RootShell.mountRoot();
            }
            if (root == null) {
                lastError = "Root در دسترس نیست؛ قواعد ممکن است باقی مانده باشند. پس از فعال شدن Root دوباره «پاک‌سازی قواعد» را بزن یا گوشی را ریبوت کن.";
                phase = "error";
                summary = "";
                log("خطا: " + lastError);
                tornDown.set(true);
                updateNotification("خطا: قواعد پاک نشد");
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
                return;
            }
            cleanupRuntime(true);
            tornDown.set(true);
            phase = "idle";
            summary = "";
            lastError = null;
            log("قواعد پاک شد.");
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        } finally {
            busy.set(false);
        }
    }

    private void cleanupRuntime(boolean report) {
        active = false;
        DnsForwarder currentDns = dns;
        dns = null;
        if (currentDns != null) {
            currentDns.stop();
        }
        RootShell shell = root;
        if (shell != null) {
            try {
                Gateway.cleanup(shell);
            } catch (Exception e) {
                if (report) {
                    log("پاک‌سازی ناقص: " + messageOf(e));
                }
            }
            shell.close();
            root = null;
        }
        state = null;
        vpnNetwork = null;
    }

    private Network findVpnNetwork() {
        if (connectivityManager == null) {
            return null;
        }
        Network fallback = null;
        for (Network network : connectivityManager.getAllNetworks()) {
            NetworkCapabilities caps = connectivityManager.getNetworkCapabilities(network);
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                continue;
            }
            if (fallback == null) {
                fallback = network;
            }
            LinkProperties properties = connectivityManager.getLinkProperties(network);
            if (properties != null && vpn != null && vpn.equals(properties.getInterfaceName())) {
                return network;
            }
        }
        return fallback;
    }

    private List<String> resolveUpstreams(Network network) {
        List<String> result = new ArrayList<>();
        if (dnsSpec == null || "auto".equals(dnsSpec)) {
            try {
                LinkProperties properties = connectivityManager.getLinkProperties(network);
                if (properties != null) {
                    for (InetAddress address : properties.getDnsServers()) {
                        if (address instanceof Inet4Address) {
                            String ip = address.getHostAddress();
                            if (ip != null && !result.contains(ip)) {
                                result.add(ip);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        } else if (dnsSpec.matches("^((25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1?\\d?\\d)$")) {
            result.add(dnsSpec);
        }
        if (result.isEmpty()) {
            result.add("1.1.1.1");
        }
        if (result.size() > 3) {
            return new ArrayList<>(result.subList(0, 3));
        }
        return result;
    }

    private void startWatchdog() {
        stopWatchdog();
        watchdog = new Thread(() -> {
            boolean warnedVpn = false;
            boolean warnedRules = false;
            while (active && !Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(12000);
                } catch (InterruptedException e) {
                    return;
                }
                if (!active) {
                    return;
                }
                RootShell shell = root;
                if (shell == null) {
                    return;
                }
                String link = shell.out("ip -o link show dev " + vpn + " 2>/dev/null");
                if (link.isEmpty() && !warnedVpn) {
                    warnedVpn = true;
                    log("هشدار: اینترفیس VPN قطع شد؛ دستگاه‌های مهمان اینترنت ندارند.");
                    updateNotification("VPN قطع شد — توقف کن یا دوباره وصل شو");
                } else if (!link.isEmpty()) {
                    warnedVpn = false;
                }
                if (!Gateway.isRuleInstalled(shell) && !warnedRules) {
                    warnedRules = true;
                    log("هشدار: قاعده مسیر حذف شده است؛ برای ترمیم، توقف و دوباره شروع کن.");
                }
            }
        }, "vpnhotspot-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    private void stopWatchdog() {
        Thread thread = watchdog;
        watchdog = null;
        if (thread != null) {
            thread.interrupt();
        }
    }

    @Override
    public void onDestroy() {
        stopWatchdog();
        active = false;
        if (!tornDown.get()) {
            phase = "idle";
            DnsForwarder currentDns = dns;
            dns = null;
            if (currentDns != null) {
                currentDns.stop();
            }
            RootShell temp = root;
            if (temp == null) {
                temp = RootShell.mountRoot();
            }
            if (temp != null) {
                Gateway.cleanup(temp);
                if (temp != root) {
                    temp.close();
                }
            }
            if (root != null) {
                root.close();
                root = null;
            }
            tornDown.set(true);
        }
        if (worker != null) {
            worker.shutdownNow();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void log(String message) {
        String stamp = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (LOG_BUFFER) {
            LOG_BUFFER.append('[').append(stamp).append("] ").append(message).append('\n');
            if (LOG_BUFFER.length() > 24000) {
                LOG_BUFFER.delete(0, LOG_BUFFER.length() - 20000);
            }
        }
        Log.d(TAG, message);
    }

    private void createChannel() {
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.notification_channel_desc));
        channel.setShowBadge(false);
        notificationManager.createNotificationChannel(channel);
    }

    private Notification buildNotification(String text) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stopIntent = new Intent(this, HotspotService.class).setAction(ACTION_STOP);
        PendingIntent stop = PendingIntent.getService(this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_vpn)
                .setContentTitle(getString(R.string.notification_title))
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(R.drawable.ic_stop, getString(R.string.notification_stop), stop);
        return builder.build();
    }

    private void startForegroundSafely(Notification notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void updateNotification(String text) {
        try {
            notificationManager.notify(NOTIFICATION_ID, buildNotification(text));
        } catch (Exception ignored) {
        }
    }

    private static String messageOf(Exception e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            return e.getClass().getSimpleName();
        }
        return message;
    }
}
