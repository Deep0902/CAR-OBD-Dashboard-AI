package com.carobd.kushaq;

import android.content.Intent;
import android.content.pm.ApplicationInfo;

import androidx.annotation.NonNull;
import androidx.car.app.CarAppService;
import androidx.car.app.Screen;
import androidx.car.app.Session;
import androidx.car.app.validation.HostValidator;

/**
 * Android Auto entry point. The car shows {@link CarDashScreen}: the main live readings, read from the
 * same dashboard engine the phone app runs (http://127.0.0.1:8327/api/state).
 */
public class CarDashService extends CarAppService {
    @NonNull
    @Override
    public HostValidator createHostValidator() {
        // Sideloaded / debug builds: accept any Android Auto host. A Play Store release would list the
        // allowed hosts instead (R.array.hosts_allowlist_sample in Google's samples).
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            return HostValidator.ALLOW_ALL_HOSTS_VALIDATOR;
        }
        return new HostValidator.Builder(getApplicationContext())
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build();
    }

    @NonNull
    @Override
    public Session onCreateSession() {
        return new Session() {
            @NonNull
            @Override
            public Screen onCreateScreen(@NonNull Intent intent) {
                return new CarDashScreen(getCarContext());
            }
        };
    }
}
