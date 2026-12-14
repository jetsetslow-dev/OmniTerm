package com.jetsetslow.omniterm;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/**
 * Stands in for a privileged sender app (Contacts) in E2eIncomingTest: declared in the test
 * APK's own manifest with READ_CONTACTS (see src/androidTest/AndroidManifest.xml), it fires the
 * SEND intent to the app's IncomingActivity with the read grant on it. A shell `am start`
 * cannot issue that grant on API 35 ("use startActivityAsCaller() instead"), and the app's own
 * uid must never hold READ_CONTACTS — so the grant has to come from a holder, like the real
 * Contacts app. Written in Java because a shell-launched activity in the test process has no
 * Kotlin runtime on its classloader. Finishes at once; the grant it issued is what the
 * receiving flow under test (read → forward with grant → MainActivity → upload) depends on.
 */
public class E2eGrantSenderActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String cardText = getIntent().getStringExtra("card");
        if (cardText != null) {
            Uri card = Uri.parse(cardText);
            String appPackage = getPackageName().replaceFirst("\\.test$", "");
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/x-vcard");
            send.setData(card);
            send.putExtra(Intent.EXTRA_STREAM, card);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            send.setComponent(new ComponentName(
                appPackage, "com.jetsetslow.omniterm.incoming.IncomingActivity"));
            startActivity(send);
        }
        finish();
    }
}
