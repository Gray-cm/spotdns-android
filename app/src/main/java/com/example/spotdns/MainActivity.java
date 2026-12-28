package com.example.spotdns;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.net.VpnService;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.net.IDN;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

public final class MainActivity extends Activity {
    private static final int REQUEST_VPN = 1;
    private static final String PREFS = "spotdns";
    private static final String PREF_DOMAINS = "domains";
    private TextView statusView;
    private TextView muteStatusView;
    private LinearLayout domainsView;
    private EditText domainInput;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        showScreen();
    }

    private void updateMuteStatus() {
        if (muteStatusView == null) {
            return;
        }
        ComponentName service = new ComponentName(this, SpotifyAdMuteService.class);
        String enabledServices = Settings.Secure.getString(
                getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        boolean enabled = false;
        if (enabledServices != null) {
            for (String component : enabledServices.split(":")) {
                if (service.flattenToString().equalsIgnoreCase(component)) {
                    enabled = true;
                    break;
                }
            }
        }
        muteStatusView.setText(enabled
                ? "Ad mute assist is enabled (best effort)"
                : "Ad mute assist is off");
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (statusView != null) {
            updateStatus();
            updateMuteStatus();
        }
    }

    private void showScreen() {
        int pad = dp(20);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setGravity(Gravity.TOP);

        TextView title = new TextView(this);
        title.setText("SpotDNS");
        title.setTextSize(28);
        root.addView(title);

        TextView intro = new TextView(this);
        intro.setText("Local DNS filtering for Spotify on this device. No root required.");
        intro.setTextSize(16);
        intro.setPadding(0, dp(8), 0, dp(14));
        root.addView(intro);

        statusView = new TextView(this);
        statusView.setTextSize(16);
        statusView.setPadding(0, 0, 0, dp(12));
        root.addView(statusView);

        Button toggleButton = new Button(this);
        toggleButton.setText("Start DNS filter");
        toggleButton.setOnClickListener(v -> startFilter());
        root.addView(toggleButton);

        Button stopButton = new Button(this);
        stopButton.setText("Stop DNS filter");
        stopButton.setOnClickListener(v -> stopFilter());
        root.addView(stopButton);

        TextView muteWarning = new TextView(this);
        muteWarning.setText("Optional: mute clearly labeled ads while Spotify is visible. This temporarily changes device-wide media volume and restores the previous level afterward.");
        muteWarning.setTextSize(14);
        muteWarning.setPadding(0, dp(14), 0, dp(6));
        root.addView(muteWarning);

        muteStatusView = new TextView(this);
        muteStatusView.setTextSize(15);
        muteStatusView.setPadding(0, 0, 0, dp(4));
        root.addView(muteStatusView);

        Button accessibilityButton = new Button(this);
        accessibilityButton.setText("Configure ad mute assist");
        accessibilityButton.setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        root.addView(accessibilityButton);

        TextView warning = new TextView(this);
        warning.setText("This is not a full BlockTheSpot port. DNS filtering cannot reliably remove Spotify ads or bypass skip limits; endpoints change and some may be shared with playback.");
        warning.setTextSize(14);
        warning.setPadding(0, dp(12), 0, dp(18));
        root.addView(warning);

        TextView listTitle = new TextView(this);
        listTitle.setText("Blocked domains (and their subdomains)");
        listTitle.setTextSize(18);
        root.addView(listTitle);

        domainsView = new LinearLayout(this);
        domainsView.setOrientation(LinearLayout.VERTICAL);
        domainsView.setPadding(0, dp(8), 0, dp(8));
        root.addView(domainsView);

        domainInput = new EditText(this);
        domainInput.setSingleLine(true);
        domainInput.setHint("example.com");
        domainInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        root.addView(domainInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button addButton = new Button(this);
        addButton.setText("Add domain");
        addButton.setOnClickListener(v -> addDomain());
        root.addView(addButton);

        Button resetButton = new Button(this);
        resetButton.setText("Restore starter domain");
        resetButton.setOnClickListener(v -> {
            Set<String> domains = new LinkedHashSet<>();
            domains.add(DnsFilterVpnService.STARTER_DOMAIN);
            saveDomains(domains);
        });
        root.addView(resetButton);

        setContentView(root);
        refreshDomains();
        updateStatus();
        updateMuteStatus();
    }

    private void startFilter() {
        Intent prepareIntent = VpnService.prepare(this);
        if (prepareIntent != null) {
            startActivityForResult(prepareIntent, REQUEST_VPN);
        } else {
            startVpnService();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_VPN && resultCode == RESULT_OK) {
            startVpnService();
        }
    }

    private void startVpnService() {
        Intent intent = new Intent(this, DnsFilterVpnService.class)
                .setAction(DnsFilterVpnService.ACTION_START);
        startForegroundService(intent);
        statusView.setText("Starting…");
        statusView.postDelayed(this::updateStatus, 700);
    }

    private void stopFilter() {
        Intent intent = new Intent(this, DnsFilterVpnService.class)
                .setAction(DnsFilterVpnService.ACTION_STOP);
        startService(intent);
        statusView.setText("Stopping…");
        statusView.postDelayed(this::updateStatus, 700);
    }

    private void addDomain() {
        String input = domainInput.getText().toString().trim();
        if (input.isEmpty()) {
            return;
        }
        String normalized;
        try {
            normalized = IDN.toASCII(input, IDN.USE_STD3_ASCII_RULES)
                    .toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            domainInput.setError("Enter a valid hostname");
            return;
        }
        if (normalized.length() > 253 || !normalized.contains(".") || normalized.endsWith(".")) {
            domainInput.setError("Enter a valid hostname");
            return;
        }
        for (String label : normalized.split("\\.", -1)) {
            if (label.isEmpty() || label.length() > 63) {
                domainInput.setError("Enter a valid hostname");
                return;
            }
        }
        Set<String> domains = getDomains();
        domains.add(normalized);
        saveDomains(domains);
        domainInput.setText("");
    }

    private Set<String> getDomains() {
        String saved = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(PREF_DOMAINS, DnsFilterVpnService.STARTER_DOMAIN);
        Set<String> domains = new LinkedHashSet<>();
        for (String line : saved.split("\\n")) {
            if (!line.trim().isEmpty()) {
                domains.add(line.trim());
            }
        }
        return domains;
    }

    private void saveDomains(Set<String> domains) {
        StringBuilder saved = new StringBuilder();
        for (String domain : domains) {
            if (saved.length() > 0) {
                saved.append('\n');
            }
            saved.append(domain);
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(PREF_DOMAINS, saved.toString()).apply();
        refreshDomains();
    }

    private void refreshDomains() {
        if (domainsView == null) {
            return;
        }
        domainsView.removeAllViews();
        Set<String> domains = getDomains();
        if (domains.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No domains configured");
            domainsView.addView(empty);
        }
        for (String domain : domains) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = new TextView(this);
            label.setText(domain);
            label.setTextSize(14);
            row.addView(label, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            Button removeButton = new Button(this);
            removeButton.setText("Remove");
            removeButton.setOnClickListener(v -> {
                Set<String> updated = getDomains();
                updated.remove(domain);
                saveDomains(updated);
            });
            row.addView(removeButton);
            domainsView.addView(row);
        }
    }

    private void updateStatus() {
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        boolean active = prefs.getBoolean(DnsFilterVpnService.PREF_ACTIVE, false);
        String error = prefs.getString(DnsFilterVpnService.PREF_ERROR, "");
        if (active) {
            statusView.setText("DNS filter is active");
        } else if (!error.isEmpty()) {
            statusView.setText("Filter did not start: " + error);
        } else {
            statusView.setText("DNS filter is off");
        }
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
