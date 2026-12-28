package com.example.spotdns;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class DnsFilterVpnService extends VpnService {
    public static final String ACTION_START = "io.github.graycm.spotdns.START";
    public static final String ACTION_STOP = "io.github.graycm.spotdns.STOP";
    public static final String PREF_ACTIVE = "active";
    public static final String PREF_ERROR = "last_error";
    public static final String STARTER_DOMAIN = "ads-fa.spotify.com";
    private static final String TAG = "SpotDNS";
    private static final String PREFS = "spotdns";
    private static final String PREF_DOMAINS = "domains";
    private static final String CHANNEL_ID = "spotdns_filter";
    private static final int NOTIFICATION_ID = 1001;
    private static final byte[] DNS_SERVER = {(byte) 10, 77, 0, 1};
    private static final byte[] VPN_ADDRESS = {(byte) 10, 77, 0, 2};
    private static final InetAddress UPSTREAM;

    static {
        try {
            UPSTREAM = InetAddress.getByAddress(new byte[]{1, 1, 1, 1});
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private ParcelFileDescriptor tunnel;
    private Thread worker;
    private volatile boolean running;
    private volatile int generation;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopFilter();
            stopSelf();
            return START_NOT_STICKY;
        }
        createNotificationChannel();
        startForeground(NOTIFICATION_ID, buildNotification());
        if (!running) {
            startFilter();
        }
        return START_NOT_STICKY;
    }

    private void startFilter() {
        int workerGeneration = ++generation;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(PREF_ERROR).apply();
        try {
            Builder builder = new Builder()
                    .setSession("SpotDNS")
                    .setMtu(1500)
                    .addAddress(InetAddress.getByAddress(VPN_ADDRESS), 32)
                    .addDnsServer(InetAddress.getByAddress(DNS_SERVER))
                    .addRoute(InetAddress.getByAddress(DNS_SERVER), 32);
            builder.addAllowedApplication("com.spotify.music");
            tunnel = builder.establish();
            if (tunnel == null) {
                throw new IOException("Android did not create the VPN tunnel");
            }
            ParcelFileDescriptor activeTunnel = tunnel;
            running = true;
            setActive(true);
            worker = new Thread(
                    () -> readTunnel(activeTunnel, workerGeneration), "spotdns-dns-tunnel");
            worker.start();
        } catch (Exception e) {
            Log.e(TAG, "Could not start DNS filter", e);
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean(PREF_ACTIVE, false)
                    .putString(PREF_ERROR, e.getMessage() == null
                            ? "Check that Spotify is installed and no other VPN is active"
                            : e.getMessage())
                    .apply();
            closeTunnel();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private void readTunnel(ParcelFileDescriptor activeTunnel, int workerGeneration) {
        byte[] buffer = new byte[32767];
        try (FileInputStream input = new FileInputStream(activeTunnel.getFileDescriptor());
             FileOutputStream output = new FileOutputStream(activeTunnel.getFileDescriptor())) {
            while (running && workerGeneration == generation) {
                int length = input.read(buffer);
                if (length <= 0) {
                    continue;
                }
                byte[] response = processPacket(buffer, length);
                if (response != null) {
                    output.write(response);
                }
            }
        } catch (IOException e) {
            if (running && workerGeneration == generation) {
                Log.e(TAG, "DNS tunnel stopped unexpectedly", e);
            }
        } finally {
            closeDescriptor(activeTunnel);
            if (workerGeneration == generation) {
                running = false;
                setActive(false);
                tunnel = null;
                stopSelf();
            }
        }
    }

    private byte[] processPacket(byte[] packet, int length) {
        if (length < 28 || (packet[0] >>> 4 & 0x0f) != 4 || packet[9] != 17) {
            return null;
        }
        int ipHeaderLength = (packet[0] & 0x0f) * 4;
        if (ipHeaderLength < 20 || length < ipHeaderLength + 8) {
            return null;
        }
        int fragment = unsignedShort(packet, 6);
        if ((fragment & 0x3fff) != 0) {
            return null;
        }
        int sourcePort = unsignedShort(packet, ipHeaderLength);
        int destinationPort = unsignedShort(packet, ipHeaderLength + 2);
        int udpLength = unsignedShort(packet, ipHeaderLength + 4);
        if (destinationPort != 53 || udpLength < 20 || length < ipHeaderLength + udpLength) {
            return null;
        }
        int dnsOffset = ipHeaderLength + 8;
        int dnsLength = udpLength - 8;
        byte[] query = new byte[dnsLength];
        System.arraycopy(packet, dnsOffset, query, 0, dnsLength);
        String hostname = queriedHostname(query);
        byte[] answer;
        if (hostname != null && isBlocked(hostname)) {
            answer = dnsError(query, 3);
        } else {
            answer = forwardDns(query);
        }
        return buildIpv4UdpResponse(packet, ipHeaderLength, sourcePort, destinationPort, answer);
    }

    private byte[] forwardDns(byte[] query) {
        try (DatagramSocket socket = new DatagramSocket()) {
            if (!protect(socket)) {
                throw new IOException("Could not protect upstream DNS socket from VPN routing");
            }
            socket.setSoTimeout(2500);
            socket.send(new DatagramPacket(query, query.length, UPSTREAM, 53));
            byte[] response = new byte[4096];
            DatagramPacket received = new DatagramPacket(response, response.length);
            socket.receive(received);
            byte[] answer = new byte[received.getLength()];
            System.arraycopy(received.getData(), received.getOffset(), answer, 0, answer.length);
            return answer;
        } catch (SocketTimeoutException e) {
            Log.w(TAG, "Upstream DNS timed out");
            return dnsError(query, 2);
        } catch (IOException e) {
            Log.e(TAG, "Upstream DNS request failed", e);
            return dnsError(query, 2);
        }
    }

    private boolean isBlocked(String hostname) {
        String saved = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(PREF_DOMAINS, STARTER_DOMAIN);
        Set<String> domains = new HashSet<>();
        for (String domain : saved.split("\\n")) {
            domains.add(domain.trim().toLowerCase(Locale.ROOT));
        }
        String name = hostname.toLowerCase(Locale.ROOT);
        for (String domain : domains) {
            if (!domain.isEmpty() && (name.equals(domain) || name.endsWith("." + domain))) {
                return true;
            }
        }
        return false;
    }

    private static String queriedHostname(byte[] dns) {
        if (dns.length < 17 || (dns[2] & 0x80) != 0 || unsignedShort(dns, 4) != 1) {
            return null;
        }
        StringBuilder name = new StringBuilder();
        int offset = 12;
        while (offset < dns.length) {
            int labelLength = dns[offset++] & 0xff;
            if (labelLength == 0) {
                return name.length() == 0 ? null : name.toString();
            }
            if ((labelLength & 0xc0) != 0 || labelLength > 63 || offset + labelLength > dns.length) {
                return null;
            }
            if (name.length() > 0) {
                name.append('.');
            }
            name.append(new String(dns, offset, labelLength, StandardCharsets.US_ASCII));
            offset += labelLength;
        }
        return null;
    }

    private static byte[] dnsError(byte[] query, int responseCode) {
        if (query.length < 12) {
            return query;
        }
        int questionEnd = questionEnd(query);
        if (questionEnd < 0) {
            return query;
        }
        byte[] answer = new byte[questionEnd];
        System.arraycopy(query, 0, answer, 0, questionEnd);
        answer[2] = (byte) (0x80 | (query[2] & 0x01));
        answer[3] = (byte) (0x80 | (responseCode & 0x0f));
        answer[6] = 0;
        answer[7] = 0;
        answer[8] = 0;
        answer[9] = 0;
        answer[10] = 0;
        answer[11] = 0;
        return answer;
    }

    private static int questionEnd(byte[] dns) {
        int offset = 12;
        while (offset < dns.length) {
            int labelLength = dns[offset++] & 0xff;
            if (labelLength == 0) {
                return offset + 4 <= dns.length ? offset + 4 : -1;
            }
            if ((labelLength & 0xc0) != 0 || labelLength > 63 || offset + labelLength > dns.length) {
                return -1;
            }
            offset += labelLength;
        }
        return -1;
    }

    private static byte[] buildIpv4UdpResponse(
            byte[] request, int ipHeaderLength, int sourcePort, int destinationPort, byte[] dns) {
        if (dns.length > 1400) {
            dns = dnsError(dns, 2);
        }
        int udpLength = 8 + dns.length;
        int totalLength = 20 + udpLength;
        byte[] response = new byte[totalLength];
        response[0] = 0x45;
        response[1] = 0;
        putShort(response, 2, totalLength);
        response[4] = request[4];
        response[5] = request[5];
        response[6] = 0;
        response[7] = 0;
        response[8] = 64;
        response[9] = 17;
        System.arraycopy(request, ipHeaderLength + 16, response, 12, 4);
        System.arraycopy(request, ipHeaderLength + 12, response, 16, 4);
        putShort(response, 10, checksum(response, 0, 20));
        putShort(response, 20, destinationPort);
        putShort(response, 22, sourcePort);
        putShort(response, 24, udpLength);
        putShort(response, 26, 0);
        System.arraycopy(dns, 0, response, 28, dns.length);
        return response;
    }

    private static int checksum(byte[] bytes, int offset, int length) {
        long sum = 0;
        for (int i = offset; i < offset + length; i += 2) {
            sum += ((bytes[i] & 0xff) << 8) | (i + 1 < offset + length ? bytes[i + 1] & 0xff : 0);
        }
        while ((sum >>> 16) != 0) {
            sum = (sum & 0xffff) + (sum >>> 16);
        }
        return (int) (~sum) & 0xffff;
    }

    private static int unsignedShort(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xff) << 8) | (bytes[offset + 1] & 0xff);
    }

    private static void putShort(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) (value >>> 8);
        bytes[offset + 1] = (byte) value;
    }

    private void setActive(boolean active) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(PREF_ACTIVE, active).apply();
    }

    private Notification buildNotification() {
        Intent openApp = new Intent(this, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, openApp,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("SpotDNS is active")
                .setContentText("Filtering Spotify DNS requests")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .build();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "DNS filter", NotificationManager.IMPORTANCE_LOW);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
    }

    private void stopFilter() {
        running = false;
        setActive(false);
        closeTunnel();
        stopForeground(STOP_FOREGROUND_REMOVE);
    }

    private void closeTunnel() {
        if (tunnel != null) {
            closeDescriptor(tunnel);
            tunnel = null;
        }
    }

    private void closeDescriptor(ParcelFileDescriptor descriptor) {
        try {
            descriptor.close();
        } catch (IOException e) {
            Log.w(TAG, "Could not close VPN descriptor", e);
        }
    }

    @Override
    public void onRevoke() {
        stopFilter();
        stopSelf();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        stopFilter();
        super.onDestroy();
    }
}
