package ir.vpnhotspot;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Applies and removes the routing / NAT rules that make tethered clients use the
 * VPN tunnel. Everything is done through the rooted shell; the app itself never
 * runs as root.
 */
final class Gateway {

    interface Log {
        void log(String message);
    }

    static final String STATE_DIR = "/data/local/tmp/vpnhs";
    static final int RULE_PREF = 5250;
    static final int REPLY_RULE_PREF = 5100;
    static final int TABLE = 51820;
    private static final Pattern INET4 = Pattern.compile("inet (\\d+\\.\\d+\\.\\d+\\.\\d+)/(\\d+)");
    private static final Pattern ROUTE4 = Pattern.compile("^(\\d+\\.\\d+\\.\\d+\\.\\d+/\\d+)\\s");

    static final class State {
        String ap;
        String vpn;
        String apIp;
        String apCidr;
        String vpnIp;
        final List<String> upstreams = new ArrayList<>();
        /** Full iptables/ip6tables deletion commands for every rule we added. */
        final List<String> deletions = new ArrayList<>();
        String cleanupScript;
    }

    private Gateway() {
    }

    static State start(RootShell root, String ap, String vpn, List<String> requestedUpstreams,
                       Log log) throws Exception {
        State state = new State();
        state.ap = ap;
        state.vpn = vpn;

        RootShell.Result link = root.sh("ip -o link show dev " + ap + " 2>/dev/null");
        if (!link.ok() || link.out.isEmpty()) {
            throw new Exception("اینترفیس هات‌اسپات پیدا نشد: " + ap);
        }
        link = root.sh("ip -o link show dev " + vpn + " 2>/dev/null");
        if (!link.ok() || link.out.isEmpty()) {
            throw new Exception("اینترفیس VPN پیدا نشد: " + vpn);
        }

        String[] apAddress = addressOf(root, ap);
        String[] vpnAddress = addressOf(root, vpn);
        if (apAddress == null) {
            throw new Exception("اینترفیس " + ap + " آدرس IPv4 ندارد؛ هات‌اسپات را روشن کن.");
        }
        if (vpnAddress == null) {
            throw new Exception("اینترفیس " + vpn + " آدرس IPv4 ندارد. یک VPN مبتنی بر IPv4 وصل کن.");
        }
        state.apIp = apAddress[0];
        state.apCidr = subnetOf(root, ap, apAddress[0], Integer.parseInt(apAddress[1]));
        state.vpnIp = vpnAddress[0];

        Set<String> upstreams = new LinkedHashSet<>();
        if (requestedUpstreams != null) {
            for (String upstream : requestedUpstreams) {
                if (isIpv4(upstream) && !upstream.equals(state.apIp)) {
                    upstreams.add(upstream);
                }
            }
        }
        if (upstreams.isEmpty()) {
            upstreams.add("1.1.1.1");
        }
        state.upstreams.addAll(upstreams);

        // Clear rules left by an earlier, possibly crashed, run.
        root.sh("if [ -f " + STATE_DIR + "/cleanup.sh ]; then sh " + STATE_DIR + "/cleanup.sh; fi");
        root.sh("rm -rf " + STATE_DIR);
        must(root, "mkdir -p " + STATE_DIR + " && chmod 700 " + STATE_DIR);

        try {
            configureDataPath(root, log, state);
            writeCleanupScript(root, state);
            verify(root, log, state);
            return state;
        } catch (Exception failure) {
            try {
                if (state.cleanupScript != null) {
                    root.sh("sh " + state.cleanupScript);
                } else {
                    emergencyCleanup(root, state);
                }
            } catch (Exception ignored) {
            }
            throw failure;
        }
    }

    private static void configureDataPath(RootShell root, Log log, State state) throws Exception {
        must(root, "echo 1 > /proc/sys/net/ipv4/ip_forward");
        must(root, "ip link set " + state.vpn + " up");
        must(root, "ip link set " + state.ap + " up");

        // Dedicated policy table: every packet sourced from the hotspot subnet
        // leaves through the tunnel, even if Android's main table still points
        // at Wi-Fi or mobile data.
        root.sh("ip rule del pref " + RULE_PREF + " 2>/dev/null");
        root.sh("ip route flush table " + TABLE + " 2>/dev/null");
        must(root, "ip route replace default dev " + state.vpn + " table " + TABLE);
        must(root, "ip route replace " + state.apCidr + " dev " + state.ap + " table " + TABLE);
        must(root, "ip rule add from " + state.apCidr + " lookup " + TABLE + " pref " + RULE_PREF);

        // DNS replies are generated with source = the AP address. If the app's
        // traffic is marked as VPN traffic, the reply would otherwise be looked
        // up in the VPN table and never reach the guest. Force that exact flow
        // through the main table before any VPN policy rule.
        root.sh("ip rule del pref " + REPLY_RULE_PREF + " 2>/dev/null");
        must(root, "ip rule add from " + state.apIp + " to " + state.apCidr + " lookup main pref " + REPLY_RULE_PREF);

        // Keep the DNS upstream itself inside the tunnel. This route is
        // required, not best-effort: without it the upstream query could leak
        // through Wi-Fi or mobile data when the VPN uses split tunneling.
        for (String upstream : state.upstreams) {
            must(root, "ip route replace " + upstream + "/32 dev " + state.vpn);
        }

        // NAT: redirect client DNS to the app's high port on the AP address, so
        // the system's dnsmasq keeps port 53 and DHCP is left untouched.
        addRule(root, log, state, "iptables", "nat", "PREROUTING", 1,
                "-i " + state.ap + " -p udp --dport 53 -j DNAT --to-destination " + state.apIp + ":" + DnsForwarder.LISTEN_PORT, true);
        addRule(root, log, state, "iptables", "nat", "PREROUTING", 1,
                "-i " + state.ap + " -p tcp --dport 53 -j DNAT --to-destination " + state.apIp + ":" + DnsForwarder.LISTEN_PORT, true);
        addRule(root, log, state, "iptables", "nat", "POSTROUTING", 1,
                "-s " + state.apCidr + " -o " + state.vpn + " -j MASQUERADE", true);
        addRule(root, log, state, "iptables", "filter", "FORWARD", 1,
                "-i " + state.ap + " -o " + state.vpn + " -j ACCEPT", true);
        addRule(root, log, state, "iptables", "filter", "FORWARD", 2,
                "-i " + state.vpn + " -o " + state.ap + " -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT", true);
        addRule(root, log, state, "iptables", "filter", "INPUT", 1,
                "-i " + state.ap + " -p udp --dport " + DnsForwarder.LISTEN_PORT + " -j ACCEPT", true);
        addRule(root, log, state, "iptables", "filter", "INPUT", 1,
                "-i " + state.ap + " -p tcp --dport " + DnsForwarder.LISTEN_PORT + " -j ACCEPT", true);

        // Block IPv6 from guests: a dual-stack client could otherwise bypass the
        // IPv4-only tunnel. The user can still use IPv4 normally.
        addRule(root, log, state, "ip6tables", "filter", "FORWARD", 1,
                "-i " + state.ap + " -j REJECT", false);
        addRule(root, log, state, "ip6tables", "filter", "INPUT", 1,
                "-i " + state.ap + " -p udp --dport 53 -j REJECT", false);
        addRule(root, log, state, "ip6tables", "filter", "INPUT", 1,
                "-i " + state.ap + " -p tcp --dport 53 -j REJECT", false);

        log.log("مسیرها و NAT اعمال شد؛ NAT به " + state.vpnIp + " از طریق " + state.vpn);
    }

    /**
     * Adds one rule and remembers the matching delete command. The insert and
     * delete forms differ (chain name and position), which is why both are built
     * here instead of reusing the insert string for deletion.
     */
    private static void addRule(RootShell root, Log log, State state, String binary, String table,
                                String chain, int position, String spec, boolean required) throws Exception {
        String tableArg = "filter".equals(table) ? "" : " -t " + table;
        RootShell.Result added = root.sh(binary + " -w 2" + tableArg + " -I " + chain + " " + position + " " + spec);
        if (!added.ok()) {
            if (required) {
                throw new Exception("افزودن قاعده firewall ناموفق بود:\n" + firstLine(added.out));
            }
            log.log("هشدار: قاعده firewall اعمال نشد: " + firstLine(added.out));
            return;
        }
        state.deletions.add(binary + " -w 2" + tableArg + " -D " + chain + " " + spec);
    }

    private static void emergencyCleanup(RootShell root, State state) {
        for (String deletion : state.deletions) {
            root.sh(deletion + " 2>/dev/null");
        }
        root.sh("ip rule del pref " + REPLY_RULE_PREF + " 2>/dev/null");
        root.sh("ip rule del pref " + RULE_PREF + " 2>/dev/null");
        root.sh("ip route flush table " + TABLE + " 2>/dev/null");
        for (String upstream : state.upstreams) {
            root.sh("ip route del " + upstream + "/32 dev " + state.vpn + " 2>/dev/null");
        }
        root.sh("rm -rf " + STATE_DIR);
    }

    private static void writeCleanupScript(RootShell root, State state) throws Exception {
        String path = STATE_DIR + "/cleanup.sh";
        List<String> lines = new ArrayList<>();
        lines.add("#!/system/bin/sh");
        lines.add("# Generated by VPN Hotspot. Safe to run more than once.");
        for (String deletion : state.deletions) {
            lines.add(deletion + " 2>/dev/null");
        }
        lines.add("ip rule del pref " + REPLY_RULE_PREF + " 2>/dev/null");
        lines.add("ip rule del pref " + RULE_PREF + " 2>/dev/null");
        lines.add("ip route flush table " + TABLE + " 2>/dev/null");
        for (String upstream : state.upstreams) {
            lines.add("ip route del " + upstream + "/32 dev " + state.vpn + " 2>/dev/null");
        }
        lines.add("rm -rf " + STATE_DIR);
        writeFile(root, path, String.join("\n", lines) + "\n");
        state.cleanupScript = path;
    }

    private static void verify(RootShell root, Log log, State state) throws Exception {
        String rule = root.out("ip rule show | grep '^" + RULE_PREF + ":'");
        if (rule.isEmpty()) {
            throw new Exception("قاعده مسیریابی VPN اعمال نشد.");
        }
        String replyRule = root.out("ip rule show | grep '^" + REPLY_RULE_PREF + ":'");
        if (replyRule.isEmpty()) {
            throw new Exception("قاعده برگشت DNS اعمال نشد.");
        }
        RootShell.Result nat = root.sh("iptables -w 2 -t nat -C POSTROUTING -s " + state.apCidr
                + " -o " + state.vpn + " -j MASQUERADE");
        if (!nat.ok()) {
            throw new Exception("قاعده NAT اعمال نشد.");
        }
        RootShell.Result dns = root.sh("iptables -w 2 -t nat -C PREROUTING -i " + state.ap
                + " -p udp --dport 53 -j DNAT --to-destination " + state.apIp + ":" + DnsForwarder.LISTEN_PORT);
        if (!dns.ok()) {
            throw new Exception("قاعده هدایت DNS اعمال نشد.");
        }
        log.log("آماده است: " + state.apCidr + " ← " + state.vpn + " (" + state.vpnIp + ")");
    }

    static void cleanup(RootShell root) {
        root.sh("if [ -f " + STATE_DIR + "/cleanup.sh ]; then sh " + STATE_DIR + "/cleanup.sh; fi", 15000);
        root.sh("rm -rf " + STATE_DIR, 5000);
    }

    static boolean isRuleInstalled(RootShell root) {
        return root.sh("ip rule show 2>/dev/null | grep -q '^" + REPLY_RULE_PREF + ":'").ok()
                && root.sh("ip rule show 2>/dev/null | grep -q '^" + RULE_PREF + ":'").ok();
    }

    private static String[] addressOf(RootShell root, String iface) {
        RootShell.Result result = root.sh("ip -4 -o addr show dev " + iface + " 2>/dev/null");
        Matcher matcher = INET4.matcher(result.out);
        if (!matcher.find()) {
            return null;
        }
        return new String[]{matcher.group(1), matcher.group(2)};
    }

    /**
     * Some hotspots use a /32 address plus a separate connected route. In that
     * case the policy rule must match the real client subnet, not just the AP IP.
     */
    private static String subnetOf(RootShell root, String iface, String ip, int prefix) {
        // Prefer the kernel's connected route: it is already a network address
        // (host bits cleared) and also covers /32-address hotspots.
        String routes = root.out("ip -4 route show dev " + iface + " 2>/dev/null");
        Matcher matcher = ROUTE4.matcher(routes);
        while (matcher.find()) {
            String cidr = matcher.group(1);
            int slash = cidr.indexOf('/');
            int routePrefix = Integer.parseInt(cidr.substring(slash + 1));
            if (routePrefix > 0 && routePrefix < 31) {
                return cidr;
            }
        }
        if (prefix > 0 && prefix < 31) {
            return ip + "/" + prefix;
        }
        return ip + "/24";
    }

    private static void writeFile(RootShell root, String path, String content) throws Exception {
        String safe = content.replace("VPHSEOF", "VPHS_EOF");
        RootShell.Result result = root.sh("cat > " + path + " << 'VPHSEOF'\n" + safe + "\nVPHSEOF\nchmod 700 " + path);
        if (!result.ok()) {
            throw new Exception("نوشتن فایل تنظیمات ناموفق بود: " + firstLine(result.out));
        }
    }

    private static void must(RootShell root, String command) throws Exception {
        RootShell.Result result = root.sh(command);
        if (!result.ok()) {
            throw new Exception("دستور ناموفق: " + command + (result.out.isEmpty() ? "" : "\n" + firstLine(result.out)));
        }
    }

    private static String firstLine(String value) {
        if (value == null) {
            return "";
        }
        String[] lines = value.trim().split("\\n");
        return lines.length == 0 ? "" : lines[0];
    }

    private static boolean isIpv4(String value) {
        return value != null && value.matches("^((25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1?\\d?\\d)$");
    }
}
