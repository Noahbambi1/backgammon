package com.liveformstudios.backgammon;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(NearbyPlugin.class); // our own Bluetooth plugin for Nearby play
        super.onCreate(savedInstanceState);
    }
}
