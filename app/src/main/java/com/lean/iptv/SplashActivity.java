package com.lean.iptv;

import android.content.Intent;
import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;

/** Hand off immediately without a timed splash on slow devices. */
public class SplashActivity extends AppCompatActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        startActivity(new Intent(this, GridActivity.class));
        overridePendingTransition(0, 0);
        finish();
    }
}
