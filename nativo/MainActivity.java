package com.misael.motoasistente;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(MotoPlugin.class);
        super.onCreate(savedInstanceState);
    }
}
