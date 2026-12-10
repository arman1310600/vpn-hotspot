package ir.vpnhotspot;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private static final int NOTIFICATION_PERMISSION = 41;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private Spinner spAp;
    private Spinner spVpn;
    private Spinner spDns;
    private TextView tvVpnStatus;
    private TextView tvApStatus;
    private TextView tvRootStatus;
    private TextView tvLog;
    private TextView tvLogMeta;
    private TextView tvError;
    private TextView tvHint;
    private TextView tvStateTitle;
    private TextView tvSummary;
    private TextView tvStatGuests;
    private TextView tvStatIp;
    private TextView tvStatDns;
    private TextView tvVersion;
    private Button btnStart;
    private Button btnRefresh;
    private Button btnCleanup;
    private ScrollView logScroll;
    private PulseDotView pulse;
    private TunnelGraphView tunnelGraph;

    private final List<Interfaces.Entry> apEntries = new ArrayList<>();
    private final List<Interfaces.Entry> vpnEntries = new ArrayList<>();
    private final List<String> dnsLabels = new ArrayList<>();
    private final List<String> dnsValues = new ArrayList<>();

    private boolean rootOk = false;
    private String activeVpnInterface = null;
    private String lastLog = null;
    private String lastPhase = null;
    private boolean lastRootOk = false;
    private long lastRefresh = 0L;
    private boolean scanning = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        spAp = findViewById(R.id.spAp);
        spVpn = findViewById(R.id.spVpn);
        spDns = findViewById(R.id.spDns);
        tvVpnStatus = findViewById(R.id.tvVpnStatus);
        tvApStatus = findViewById(R.id.tvApStatus);
        tvRootStatus = findViewById(R.id.tvRootStatus);
        tvLog = findViewById(R.id.tvLog);
        tvLogMeta = findViewById(R.id.tvLogMeta);
        tvError = findViewById(R.id.tvError);
        tvHint = findViewById(R.id.tvHint);
        tvStateTitle = findViewById(R.id.tvStateTitle);
        tvSummary = findViewById(R.id.tvSummary);
        tvStatGuests = findViewById(R.id.tvStatGuests);
        tvStatIp = findViewById(R.id.tvStatIp);
        tvStatDns = findViewById(R.id.tvStatDns);
        tvVersion = findViewById(R.id.tvVersion);
        btnStart = findViewById(R.id.btnStart);
        btnRefresh = findViewById(R.id.btnRefresh);
        btnCleanup = findViewById(R.id.btnCleanup);
        logScroll = findViewById(R.id.logScroll);
        pulse = findViewById(R.id.pulse);
        tunnelGraph = findViewById(R.id.tunnelGraph);

        spDns.setOnItemSelectedListener(new SimpleSelectListener());
        btnRefresh.setOnClickListener(v -> refreshInterfaces());
        findViewById(R.id.btnSettings).setOnClickListener(v -> openHotspotSettings());
        btnStart.setOnClickListener(v -> onPrimaryClicked());
        btnCleanup.setOnClickListener(v -> cleanupRules());
        tvVersion.setOnClickListener(v -> openRepository());
        tvSummary.setOnClickListener(v -> openRepository());

        requestNotificationPermission();
        renderStatic();
        refreshInterfaces();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(tick);
        handler.post(tick);
        if (lastRefresh > 0 && System.currentTimeMillis() - lastRefresh > 8000) {
            refreshInterfaces();
        }
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(tick);
        super.onPause();
    }

    private void renderStatic() {
        tvVersion.setText(getString(R.string.version_pill));
        tvStateTitle.setText(R.string.state_idle_title);
        tvSummary.setText(R.string.state_idle_sub);
        pulse.setState(getColor(R.color.muted2), false);
        tvStatGuests.setText(R.string.dash);
        tvStatIp.setText(R.string.dash);
        tvStatDns.setText(R.string.dash);
        setBadge(tvVpnStatus, getString(R.string.checking), R.color.muted, R.drawable.bg_pill);
        setBadge(tvApStatus, getString(R.string.checking), R.color.muted, R.drawable.bg_pill);
        setBadge(tvRootStatus, getString(R.string.checking), R.color.muted, R.drawable.bg_pill);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            renderServiceState();
            handler.postDelayed(this, 800);
        }
    };

    private void renderServiceState() {
        String phase = HotspotService.phase();
        boolean active = HotspotService.isActive();

        if (!phase.equals(lastPhase)) {
            lastPhase = phase;
            applyPhase(phase, active);
        }

        String log = HotspotService.logText();
        if (!log.equals(lastLog)) {
            lastLog = log;
            tvLog.setText(log.isEmpty() ? getString(R.string.log_empty) : log);
            tvLogMeta.setText(getString(active ? R.string.log_meta_active : R.string.log_meta_idle));
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        }

        String error = HotspotService.lastError();
        if (error == null || error.trim().isEmpty()) {
            tvError.setVisibility(View.GONE);
        } else {
            tvError.setText(getString(R.string.status_error_prefix) + error);
            tvError.setVisibility(View.VISIBLE);
        }

        String currentSummary = getString(R.string.state_idle_sub);
        if (active) {
            String detail = HotspotService.summary();
            currentSummary = detail == null || detail.isEmpty() ? getString(R.string.state_active_sub) : detail;
        } else if ("starting".equals(phase)) {
            currentSummary = getString(R.string.state_starting_sub);
        } else if ("stopping".equals(phase)) {
            currentSummary = getString(R.string.state_stopping_sub);
        } else if ("error".equals(phase)) {
            currentSummary = getString(R.string.state_error_sub);
        }
        if (!currentSummary.contentEquals(tvSummary.getText())) {
            tvSummary.setText(currentSummary);
            crossFade(tvSummary);
        }
    }

    private void applyPhase(String phase, boolean active) {
        int color;
        int title;
        if ("starting".equals(phase)) {
            color = R.color.info;
            title = R.string.state_starting_title;
            setStartButton(R.string.starting, true, R.drawable.bg_accent, R.color.dark_text, R.drawable.ic_bolt);
        } else if ("stopping".equals(phase)) {
            color = R.color.warning;
            title = R.string.state_stopping_title;
            setStartButton(R.string.stopping, false, R.drawable.bg_ghost, R.color.muted, R.drawable.ic_stop);
        } else if (active) {
            color = R.color.success;
            title = R.string.state_active_title;
            setStartButton(R.string.stop, true, R.drawable.bg_danger, R.color.dark_text, R.drawable.ic_stop);
        } else if ("error".equals(phase)) {
            color = R.color.danger;
            title = R.string.state_error_title;
            setStartButton(R.string.start, true, R.drawable.bg_accent, R.color.dark_text, R.drawable.ic_bolt);
        } else {
            color = R.color.muted2;
            title = R.string.state_idle_title;
            setStartButton(R.string.start, true, R.drawable.bg_accent, R.color.dark_text, R.drawable.ic_bolt);
        }
        tvStateTitle.setText(title);
        tvStateTitle.setTextColor(active ? getColor(color) : getColor(R.color.text));
        pulse.setState(getColor(color), "starting".equals(phase) || "stopping".equals(phase) || active);
        if (tunnelGraph != null) {
            tunnelGraph.setActive(active);
        }
        crossFade(tvStateTitle);
    }

    private void setStartButton(int text, boolean enabled, int background, int textColor, int icon) {
        btnStart.setEnabled(enabled);
        btnStart.setText(text);
        btnStart.setBackgroundResource(background);
        int color = getColor(textColor);
        btnStart.setTextColor(color);
        btnStart.setCompoundDrawableTintList(ColorStateList.valueOf(color));
        btnStart.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
    }

    private void crossFade(View view) {
        view.setAlpha(0.3f);
        view.animate().alpha(1f).setDuration(240).start();
    }

    private void onPrimaryClicked() {
        if (HotspotService.isActive() || "starting".equals(HotspotService.phase())) {
            stopServiceAndClean();
            return;
        }
        Interfaces.Entry ap = selected(spAp, apEntries);
        Interfaces.Entry vpn = selected(spVpn, vpnEntries);
        if (!rootOk) {
            toast(R.string.toast_no_root);
            return;
        }
        if (vpn == null || vpn.ip == null || activeVpnInterface == null) {
            toast(R.string.toast_no_vpn);
            return;
        }
        if (!activeVpnInterface.equals(vpn.name)) {
            toast(R.string.toast_choose);
            return;
        }
        if (ap == null || ap.ip == null || ap.name.equals(vpn.name)) {
            toast(R.string.toast_choose);
            return;
        }
        Intent intent = new Intent(this, HotspotService.class)
                .setAction(HotspotService.ACTION_START)
                .putExtra(HotspotService.EXTRA_AP, ap.name)
                .putExtra(HotspotService.EXTRA_VPN, vpn.name)
                .putExtra(HotspotService.EXTRA_DNS, selectedDnsValue());
        startForegroundService(intent);
        toast(R.string.toast_started);
        lastPhase = null;
        applyPhase("starting", false);
    }

    private void stopServiceAndClean() {
        Intent intent = new Intent(this, HotspotService.class).setAction(HotspotService.ACTION_STOP);
        startForegroundService(intent);
        toast(R.string.toast_stopping);
        lastPhase = null;
        applyPhase("stopping", false);
    }

    private void cleanupRules() {
        if (HotspotService.isActive()) {
            stopServiceAndClean();
            return;
        }
        toast(R.string.toast_cleaning);
        btnCleanup.setEnabled(false);
        new Thread(() -> {
            RootShell shell = RootShell.mountRoot();
            boolean done = false;
            if (shell != null) {
                Gateway.cleanup(shell);
                done = !Gateway.isRuleInstalled(shell);
                shell.close();
            }
            boolean finished = done;
            runOnUiThread(() -> {
                btnCleanup.setEnabled(true);
                toast(finished ? R.string.toast_cleaned : R.string.toast_no_root);
                refreshInterfaces();
            });
        }, "cleanup-rules").start();
    }

    private void refreshInterfaces() {
        if (scanning) {
            return;
        }
        scanning = true;
        lastRefresh = System.currentTimeMillis();
        btnRefresh.setEnabled(false);
        btnRefresh.setText(R.string.refreshing);

        String previousAp = selectedName(spAp, apEntries);
        String previousVpn = selectedName(spVpn, vpnEntries);
        String previousDns = selectedDnsValue();

        new Thread(() -> {
            RootShell shell = RootShell.mountRoot();
            boolean rooted = shell != null;
            if (shell != null) {
                shell.close();
            }
            List<Interfaces.Entry> all = Interfaces.list();
            List<Interfaces.Entry> vpnCandidates = Interfaces.sortedForVpn(all);
            String vpnInterface = findActiveVpnInterface();
            List<String> vpnDns = findVpnDns();
            runOnUiThread(() -> updateInterfaces(rooted, all, vpnCandidates, vpnInterface, vpnDns,
                    previousAp, previousVpn, previousDns));
        }, "interface-scan").start();
    }

    private void updateInterfaces(boolean rooted, List<Interfaces.Entry> all,
                                  List<Interfaces.Entry> vpnCandidates, String vpnInterface,
                                  List<String> vpnDnsServers, String previousAp,
                                  String previousVpn, String previousDns) {
        scanning = false;
        rootOk = rooted;
        activeVpnInterface = vpnInterface;
        lastRefresh = System.currentTimeMillis();

        apEntries.clear();
        apEntries.add(new Interfaces.Entry(getString(R.string.choose_placeholder), null, 0));
        apEntries.addAll(all);
        vpnEntries.clear();
        vpnEntries.add(new Interfaces.Entry(getString(R.string.choose_placeholder), null, 0));
        vpnEntries.addAll(vpnCandidates);

        spAp.setAdapter(new EntryAdapter(this, apEntries));
        spVpn.setAdapter(new EntryAdapter(this, vpnEntries));
        setupDnsSpinner(vpnDnsServers, previousDns);

        selectByName(spAp, apEntries, previousAp, true);
        selectByName(spVpn, vpnEntries, previousVpn != null ? previousVpn : vpnInterface, false);

        updateStatusRows(all, vpnInterface);
        updateHint(all, vpnInterface);

        tvStatGuests.setText(subnetLabel(bestHotspot(all)));
        tvStatIp.setText(vpnInterface == null ? getString(R.string.dash) : vpnInterface);
        tvStatDns.setText(shortDns(selectedDnsValue()));

        btnRefresh.setEnabled(true);
        btnRefresh.setText(R.string.refresh_short);

        boolean rootChanged = rooted != lastRootOk;
        lastRootOk = rooted;
        if (rootChanged || lastPhase == null) {
            lastPhase = null;
            renderServiceState();
        }
    }

    /** Turns 192.168.43.1/24 into 192.168.43.0/24 so the hero card shows a real subnet. */
    private String subnetLabel(Interfaces.Entry ap) {
        if (ap == null || ap.ip == null || ap.prefix <= 0) {
            return getString(R.string.dash);
        }
        String[] parts = ap.ip.split("\\.");
        if (parts.length != 4) {
            return ap.ip;
        }
        int prefix = ap.prefix;
        long address = 0L;
        for (String part : parts) {
            address = (address << 8) | (Long.parseLong(part) & 0xFF);
        }
        long mask = prefix == 0 ? 0L : (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
        long network = address & mask;
        return ((network >> 24) & 0xFF) + "." + ((network >> 16) & 0xFF) + "."
                + ((network >> 8) & 0xFF) + "." + (network & 0xFF) + "/" + prefix;
    }

    private String shortDns(String value) {
        if (value == null || "auto".equals(value)) {
            return getString(R.string.stat_dns_auto);
        }
        return value;
    }

    private void updateStatusRows(List<Interfaces.Entry> all, String vpnInterface) {
        if (vpnInterface != null) {
            setBadge(tvVpnStatus, getString(R.string.status_connected) + " · " + vpnInterface,
                    R.color.success, R.drawable.bg_pill_accent);
        } else {
            boolean tunnelSeen = false;
            for (Interfaces.Entry entry : all) {
                if (entry.hintedVpn) {
                    tunnelSeen = true;
                    break;
                }
            }
            setBadge(tvVpnStatus, tunnelSeen ? getString(R.string.tunnel_only) : getString(R.string.status_off),
                    R.color.warning, R.drawable.bg_pill_warning);
        }

        Interfaces.Entry ap = bestHotspot(all);
        if (ap != null) {
            setBadge(tvApStatus, getString(R.string.status_found) + " · " + ap.name,
                    R.color.success, R.drawable.bg_pill_accent);
        } else {
            setBadge(tvApStatus, getString(R.string.status_not_found), R.color.warning, R.drawable.bg_pill_warning);
        }

        if (rootOk) {
            setBadge(tvRootStatus, getString(R.string.status_available) + " · su",
                    R.color.success, R.drawable.bg_pill_accent);
        } else {
            setBadge(tvRootStatus, getString(R.string.status_missing), R.color.danger, R.drawable.bg_pill_danger);
        }
    }

    private void setBadge(TextView view, String text, int color, int background) {
        view.setText(text);
        view.setTextColor(getColor(color));
        view.setBackgroundResource(background);
    }

    private void updateHint(List<Interfaces.Entry> all, String vpnInterface) {
        String hint = null;
        if (!rootOk) {
            hint = getString(R.string.warning_root);
        } else if (vpnInterface == null) {
            hint = getString(R.string.warning_vpn);
        } else if (bestHotspot(all) == null) {
            hint = getString(R.string.warning_ap);
        }
        tvHint.setText(hint == null ? "" : hint);
        tvHint.setVisibility(hint == null ? View.GONE : View.VISIBLE);
    }

    private void setupDnsSpinner(List<String> vpnDnsServers, String previousDns) {
        dnsLabels.clear();
        dnsValues.clear();
        dnsLabels.add(getString(R.string.dns_auto));
        dnsValues.add("auto");
        for (String dns : vpnDnsServers) {
            addDnsOption("VPN  ·  " + dns, dns);
        }
        addDnsOption("Cloudflare  ·  1.1.1.1", "1.1.1.1");
        addDnsOption("Google  ·  8.8.8.8", "8.8.8.8");
        addDnsOption("Quad9  ·  9.9.9.9", "9.9.9.9");

        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, R.layout.item_spinner_dropdown, dnsLabels);
        adapter.setDropDownViewResource(R.layout.item_spinner_dropdown);
        spDns.setAdapter(adapter);
        int index = dnsValues.indexOf(previousDns);
        spDns.setSelection(index >= 0 ? index : 0, false);
    }

    private void addDnsOption(String label, String value) {
        if (!dnsValues.contains(value)) {
            dnsLabels.add(label);
            dnsValues.add(value);
        }
    }

    private void selectByName(Spinner spinner, List<Interfaces.Entry> entries, String name,
                              boolean preferHotspot) {
        int index = -1;
        if (name != null) {
            for (int i = 0; i < entries.size(); i++) {
                if (name.equals(entries.get(i).name)) {
                    index = i;
                    break;
                }
            }
        }
        if (index < 0 && !entries.isEmpty()) {
            Interfaces.Entry preferred = null;
            if (preferHotspot) {
                preferred = bestHotspot(entries);
            } else if (activeVpnInterface != null) {
                for (Interfaces.Entry entry : entries) {
                    if (activeVpnInterface.equals(entry.name)) {
                        preferred = entry;
                        break;
                    }
                }
            }
            if (preferred != null) {
                index = entries.indexOf(preferred);
            }
        }
        if (index < 0) {
            index = 0;
        }
        spinner.setSelection(index, false);
    }

    private static Interfaces.Entry bestHotspot(List<Interfaces.Entry> entries) {
        Interfaces.Entry fallback = null;
        for (Interfaces.Entry entry : entries) {
            if (entry.ip == null || !entry.hintedHotspot) {
                continue;
            }
            if (entry.name.startsWith("ap") || entry.name.startsWith("softap")
                    || entry.name.startsWith("swlan") || entry.name.startsWith("wlan1")) {
                return entry;
            }
            if (fallback == null) {
                fallback = entry;
            }
        }
        return fallback;
    }

    private static Interfaces.Entry selected(Spinner spinner, List<Interfaces.Entry> entries) {
        int position = spinner.getSelectedItemPosition();
        if (position < 0 || position >= entries.size()) {
            return null;
        }
        return entries.get(position);
    }

    private static String selectedName(Spinner spinner, List<Interfaces.Entry> entries) {
        Interfaces.Entry entry = selected(spinner, entries);
        return entry == null || entry.ip == null ? null : entry.name;
    }

    private String selectedDnsValue() {
        int position = spDns.getSelectedItemPosition();
        if (position < 0 || position >= dnsValues.size()) {
            return "auto";
        }
        return dnsValues.get(position);
    }

    private String findActiveVpnInterface() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (cm == null) {
            return null;
        }
        for (Network network : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                LinkProperties properties = cm.getLinkProperties(network);
                if (properties != null && properties.getInterfaceName() != null) {
                    return properties.getInterfaceName();
                }
            }
        }
        return null;
    }

    private List<String> findVpnDns() {
        List<String> result = new ArrayList<>();
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (cm == null) {
            return result;
        }
        for (Network network : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                continue;
            }
            LinkProperties properties = cm.getLinkProperties(network);
            if (properties == null) {
                continue;
            }
            for (InetAddress address : properties.getDnsServers()) {
                if (address instanceof Inet4Address) {
                    String ip = address.getHostAddress();
                    if (ip != null && !result.contains(ip)) {
                        result.add(ip);
                    }
                }
            }
        }
        return result;
    }

    private void openHotspotSettings() {
        try {
            startActivity(new Intent("com.android.settings.TetherSettings"));
        } catch (Exception first) {
            try {
                startActivity(new Intent(Settings.ACTION_WIRELESS_SETTINGS));
            } catch (Exception second) {
                toast(R.string.toast_choose);
            }
        }
    }

    private void openRepository() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.repo_url))));
        } catch (Exception ignored) {
            toast(R.string.toast_no_browser);
        }
    }

    private void toast(int stringResource) {
        Toast.makeText(this, stringResource, Toast.LENGTH_SHORT).show();
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION);
        }
    }

    private final class SimpleSelectListener implements android.widget.AdapterView.OnItemSelectedListener {
        @Override
        public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
            tvStatDns.setText(shortDns(selectedDnsValue()));
        }

        @Override
        public void onNothingSelected(android.widget.AdapterView<?> parent) {
        }
    }

    private final class EntryAdapter extends ArrayAdapter<Interfaces.Entry> {

        EntryAdapter(Context context, List<Interfaces.Entry> entries) {
            super(context, R.layout.item_spinner, entries);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            return bind(position, convertView, parent);
        }

        @Override
        public View getDropDownView(int position, View convertView, ViewGroup parent) {
            View view = getLayoutInflater().inflate(R.layout.item_spinner_dropdown, parent, false);
            Interfaces.Entry entry = getItem(position);
            if (entry != null) {
                ((TextView) view).setText(spinnerLabel(entry));
            }
            return view;
        }

        private View bind(int position, View convertView, ViewGroup parent) {
            View view = convertView;
            if (view == null || !(view.findViewById(R.id.tvMain) instanceof TextView)) {
                view = getLayoutInflater().inflate(R.layout.item_spinner, parent, false);
            }
            Interfaces.Entry entry = getItem(position);
            if (entry == null) {
                return view;
            }
            TextView main = view.findViewById(R.id.tvMain);
            TextView tag = view.findViewById(R.id.tvTag);
            View dot = view.findViewById(R.id.vDot);

            main.setText(entry.ip == null ? entry.name : entry.name + "  ·  " + entry.ip);
            main.setTextColor(getColor(entry.ip == null ? R.color.muted : R.color.text));
            dot.setVisibility(entry.ip == null ? View.INVISIBLE : View.VISIBLE);
            int dotColor = entry.hintedVpn ? R.color.accent2 : entry.hintedHotspot ? R.color.accent : R.color.muted2;
            dot.getBackground().setTint(getColor(dotColor));

            if (entry.hintedVpn) {
                tag.setVisibility(View.VISIBLE);
                tag.setText(R.string.iface_vpn_hint);
            } else if (entry.hintedHotspot) {
                tag.setVisibility(View.VISIBLE);
                tag.setText(R.string.iface_hotspot_hint);
            } else {
                tag.setVisibility(View.GONE);
            }
            return view;
        }
    }

    private String spinnerLabel(Interfaces.Entry entry) {
        String label = entry.label();
        if (entry.hintedVpn) {
            label += "  ·  " + getString(R.string.iface_vpn_hint);
        } else if (entry.hintedHotspot) {
            label += "  ·  " + getString(R.string.iface_hotspot_hint);
        }
        return label;
    }
}
