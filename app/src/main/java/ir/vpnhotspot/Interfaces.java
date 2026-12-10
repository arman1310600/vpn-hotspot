package ir.vpnhotspot;

import java.net.Inet4Address;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/** Enumerates the network interfaces of the device for the two pickers. */
final class Interfaces {

    private static final String[] HOTSPOT_HINTS = {
            "ap", "softap", "wlan1", "swlan", "wlan0", "p2p", "rndis", "bt-pan", "usb0"
    };

    private static final String[] VPN_HINTS = {
            "tun", "tap", "ppp", "wg", "ipsec", "utun", "tailscale", "zt"
    };

    static final class Entry {
        final String name;
        final String ip;
        final int prefix;
        final boolean hintedHotspot;
        final boolean hintedVpn;

        Entry(String name, String ip, int prefix) {
            this.name = name;
            this.ip = ip;
            this.prefix = prefix;
            String lower = name.toLowerCase(Locale.US);
            this.hintedHotspot = matches(lower, HOTSPOT_HINTS);
            this.hintedVpn = matches(lower, VPN_HINTS);
        }

        private static boolean matches(String name, String[] hints) {
            for (String hint : hints) {
                if (name.startsWith(hint)) {
                    return true;
                }
            }
            return false;
        }

        String label() {
            return ip == null ? name : name + "  ·  " + ip;
        }
    }

    static List<Entry> list() {
        List<Entry> entries = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> all = NetworkInterface.getNetworkInterfaces();
            if (all == null) {
                return entries;
            }
            while (all.hasMoreElements()) {
                NetworkInterface nif = all.nextElement();
                if (!nif.isUp()) {
                    continue;
                }
                String name = nif.getName();
                if ("lo".equals(name)) {
                    continue;
                }
                String ip = null;
                int prefix = 0;
                for (InterfaceAddress address : nif.getInterfaceAddresses()) {
                    if (address.getAddress() instanceof Inet4Address) {
                        ip = address.getAddress().getHostAddress();
                        prefix = address.getNetworkPrefixLength();
                        break;
                    }
                }
                entries.add(new Entry(name, ip, prefix));
            }
        } catch (Exception ignored) {
            // some ROMs throw here; the list stays empty and the UI asks for a refresh
        }
        Collections.sort(entries, (a, b) -> {
            if (a.hintedHotspot != b.hintedHotspot) {
                return a.hintedHotspot ? -1 : 1;
            }
            return a.name.compareTo(b.name);
        });
        return entries;
    }

    static boolean looksLikeVpn(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.US);
        for (String hint : VPN_HINTS) {
            if (lower.startsWith(hint)) {
                return true;
            }
        }
        return false;
    }

    static List<Entry> sortedForVpn(List<Entry> all) {
        List<Entry> copy = new ArrayList<>(all);
        Collections.sort(copy, (a, b) -> {
            if (a.hintedVpn != b.hintedVpn) {
                return a.hintedVpn ? -1 : 1;
            }
            return a.name.compareTo(b.name);
        });
        return copy;
    }

    private Interfaces() {
    }
}
